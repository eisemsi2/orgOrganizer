package com.orgask.orchestration;

import com.orgask.authz.Authorizer;
import com.orgask.authz.Consistency;
import com.orgask.authz.ObjectRef;
import com.orgask.authz.SubjectRef;
import com.orgask.core.TenantId;
import com.orgask.core.UserId;
import com.orgask.orchestration.hold.HoldDecision;
import com.orgask.orchestration.hold.ToolReview;
import com.orgask.orchestration.workflow.HumanAnswer;
import com.orgask.orchestration.workflow.ReviewDecision;
import com.orgask.orchestration.workflow.ReviewVisibility;
import com.orgask.orchestration.workflow.TaskWorkflow;
import com.orgask.orchestration.workflow.WorkflowIds;
import com.orgask.persistence.TenantTransactions;
import io.temporal.client.WorkflowClient;
import io.temporal.client.WorkflowNotFoundException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;

/** A person's open questions (FR-C1) and their answers, and their decisions on held answers (ADR-0022). */
public final class HumanTaskService {

    public static final int MAX_ANSWER_LENGTH = 8000;

    private final TenantTransactions transactions;
    private final WorkflowClient workflows;
    private final ReviewVisibility visibility;
    private final Authorizer authorizer;

    public HumanTaskService(TenantTransactions transactions, Authorizer authorizer, WorkflowClient workflows) {
        this.transactions = Objects.requireNonNull(transactions);
        this.workflows = Objects.requireNonNull(workflows);
        this.visibility = new ReviewVisibility(authorizer);
        this.authorizer = authorizer;
    }

    public List<HumanTaskView> inbox(TenantId tenant, UserId user) {
        return transactions.inTenant(tenant, tx -> tx.sql("""
                        select h.id, h.kind, t.case_id, h.task_id, n.title, t.question, h.status, h.due_at, h.created_at,
                               h.kind = 'answer' and h.draft_response_id is not null as has_notes,
                               -- ADR-0023 §4: a hybrid node's agent that declined to draft says why
                               case when h.kind = 'answer' and h.draft_response_id is null then
                                   (select d.answer from responses d
                                    where d.task_id = h.task_id and d.status = 'draft' and d.kind = 'declined'
                                      and d.produced_by = 'hybrid'
                                    order by d.version desc limit 1)
                               end as agent_could_not_draft
                        from hitl_requests h
                        join tasks t on t.id = h.task_id
                        join nodes n on n.id = t.assignee_node_id
                        where h.recipient_user_id = ? and h.status in ('pending', 'escalated')
                          and ((h.kind in ('answer', 'approve_draft') and t.state in ('awaiting_human', 'escalated'))
                               or (h.kind = 'review' and t.state = 'awaiting_approval'))
                        order by h.created_at, h.id
                        """)
                .param(user.value())
                .query((rs, row) -> new HumanTaskView(rs.getObject("id", UUID.class), rs.getString("kind"),
                        rs.getObject("case_id", UUID.class),
                        rs.getObject("task_id", UUID.class), rs.getString("title"), rs.getString("question"),
                        rs.getString("status"), CaseService.instant(rs, "due_at"), CaseService.instant(rs, "created_at"),
                        rs.getBoolean("has_notes"), rs.getString("agent_could_not_draft")))
                .list());
    }

    /**
     * Sends a person's answer to the waiting task. The answer is stored by the workflow; it is accepted
     * if the request is still open when the workflow processes it.
     */
    public void answer(TenantId tenant, UserId user, UUID requestId, String text, boolean declined) {
        if (text == null || text.isBlank()) {
            throw new IllegalArgumentException(declined ? "give a reason for declining" : "the answer is empty");
        }
        if (text.length() > MAX_ANSWER_LENGTH) {
            throw new IllegalArgumentException("the answer is longer than " + MAX_ANSWER_LENGTH + " characters");
        }
        Request request = openQuestion(tenant, user, requestId);
        signal(request, new HumanAnswer(requestId, user.value(), text.strip(), declined));
    }

    /** A question or a draft to approve, sent to this user and still open; otherwise not found or a conflict. */
    private Request openQuestion(TenantId tenant, UserId user, UUID requestId) {
        Request request = request(tenant, user, requestId);
        if (!List.of("answer", "approve_draft").contains(request.kind())
                || !List.of("pending", "escalated").contains(request.status())
                || !List.of("awaiting_human", "escalated").contains(request.taskState())) {
            throw new ConflictException("request " + requestId + " is no longer open");
        }
        return request;
    }

    private void signal(Request request, HumanAnswer answer) {
        try {
            workflows.newWorkflowStub(TaskWorkflow.class, WorkflowIds.forTask(request.taskId())).answer(answer);
        } catch (WorkflowNotFoundException e) {
            throw new ConflictException("request " + answer.requestId() + " is no longer open");
        }
    }

    /** The draft or notes attached to {@code requestId}, for its recipient while it is open (ADR-0023 §5). */
    public DraftView draft(TenantId tenant, UserId user, UUID requestId) {
        openQuestion(tenant, user, requestId);
        return transactions.inTenant(tenant, tx -> {
            Optional<DraftView> view = tx.sql("""
                            select h.kind, h.status, h.due_at, h.draft_response_id, t.id as task_id, t.case_id,
                                   t.question, n.title, d.answer, d.confidence
                            from hitl_requests h
                            join tasks t on t.id = h.task_id
                            join nodes n on n.id = t.assignee_node_id
                            join responses d on d.id = h.draft_response_id
                            where h.id = ?""")
                    .param(requestId)
                    .query((rs, row) -> new DraftView(requestId, rs.getObject("case_id", UUID.class),
                            rs.getObject("task_id", UUID.class), rs.getString("title"), rs.getString("question"),
                            rs.getString("kind"), rs.getString("status"), CaseService.instant(rs, "due_at"),
                            rs.getString("answer"),
                            rs.getBigDecimal("confidence") == null ? null : rs.getBigDecimal("confidence").doubleValue(),
                            List.of(), List.of()))
                    .optional();
            if (view.isEmpty()) {
                throw new NotFoundException("request " + requestId + " has no draft");
            }
            DraftView v = view.get();
            UUID draftId = tx.sql("select draft_response_id from hitl_requests where id = ?").param(requestId)
                    .query(UUID.class).single();
            Map<UUID, List<EvidenceView>> evidence = evidence(tx, draftId);
            List<DraftView.Claim> claims = tx.sql("""
                            select c.id, c.text, c.label, c.categories from claims c
                            where c.response_id = ? order by c.ordinal""")
                    .param(draftId)
                    .query((rs, row) -> new DraftView.Claim(rs.getString("text"), rs.getString("label"),
                            List.of((String[]) rs.getArray("categories").getArray()),
                            evidence.getOrDefault(rs.getObject("id", UUID.class), List.of())))
                    .list();
            return new DraftView(v.requestId(), v.caseId(), v.taskId(), v.nodeTitle(), v.question(), v.kind(),
                    v.status(), v.dueAt(), v.text(), v.confidence(), claims, GapView.of(GapQueries.of(tx, draftId)));
        });
    }

    /**
     * A held answer as the reviewer of {@code requestId} sees it: only the claims they may view (AC10), with the
     * model's confidence per conflict.
     */
    public ReviewView review(TenantId tenant, UserId user, UUID requestId) {
        Request request = openReview(tenant, user, requestId);
        HeldForReview held = transactions.inTenant(tenant, tx -> {
            HeldForReview row = tx.sql("""
                            select h.id, h.draft_response_id, h.held_claim_ids, h.window_ends_at, t.case_id, t.question,
                                   n.title, r.status, r.due_at, 'tool_data' = any (h.triggered) as tool_data
                            from holds h
                            join tasks t on t.id = h.task_id
                            join nodes n on n.id = t.assignee_node_id
                            join hitl_requests r on r.task_id = h.task_id
                            where r.id = ?""")
                    .param(requestId)
                    .query((rs, n) -> new HeldForReview(rs.getObject("id", UUID.class),
                            rs.getObject("draft_response_id", UUID.class), rs.getObject("case_id", UUID.class), rs.getString("question"), rs.getString("title"),
                            rs.getString("status"), CaseService.instant(rs, "due_at"),
                            CaseService.instant(rs, "window_ends_at"),
                            Set.of((UUID[]) rs.getArray("held_claim_ids").getArray()), rs.getBoolean("tool_data"),
                            List.of(), Map.of(), List.of(), "", Optional.empty()))
                    .optional()
                    .orElseThrow(() -> new ConflictException("request " + requestId + " is no longer open"));
            UUID draftId = row.draftId();
            Map<UUID, List<EvidenceView>> evidence = evidence(tx, draftId);
            Map<UUID, Double> confidence = new HashMap<>();
            tx.sql("""
                            select (e ->> 'claim_id')::uuid as claim_id, (e ->> 'confidence')::float8 as confidence
                            from holds h cross join lateral jsonb_array_elements(h.conflicts) e
                            where h.id = ?""")
                    .param(row.holdId())
                    .query((rs, n) -> confidence.put(rs.getObject("claim_id", UUID.class), rs.getDouble("confidence")))
                    .list();
            List<ReviewView.Claim> claims = tx.sql("""
                            select c.id, c.text, c.label, c.categories,
                                   array(select e ->> 'title' from jsonb_array_elements(c.sources) e
                                         where e ->> 'type' = 'node') as titles
                            from claims c where c.response_id = ? order by c.ordinal""")
                    .param(draftId)
                    .query((rs, n) -> {
                        UUID id = rs.getObject("id", UUID.class);
                        return new ReviewView.Claim(id, rs.getString("text"), rs.getString("label"),
                                List.of((String[]) rs.getArray("categories").getArray()),
                                List.of((String[]) rs.getArray("titles").getArray()), row.heldClaimIds().contains(id),
                                confidence.get(id), evidence.getOrDefault(id, List.of()));
                    })
                    .list();
            HeldForReview withClaims = row.with(claims, ReviewVisibility.sources(tx, draftId));
            if (!row.toolData()) {
                return withClaims;
            }
            // Only for tool data: its holder releases what they read with their own access, so who receives it is
            // what they decide on (ADR-0025 §8c). Other reviews don't name the asker, as the inbox doesn't.
            return withClaims.withPath(path(tx, request.taskId()), tx.sql("""
                            select u.display_name from tasks t join cases c on c.id = t.case_id
                            join users u on u.id = c.asker_user_id where t.id = ?""")
                    .param(request.taskId()).query(String.class).single(), Optional.of(toolReview(tx, row.holdId())));
        });

        // SpiceDB is asked outside the transaction. The reviewer sees only claims whose sources they may view (AC10).
        Set<UUID> unseen = visibility.unseen(held.sources(), user.value());
        List<ReviewView.Claim> seen = held.claims().stream().filter(claim -> !unseen.contains(claim.claimId())).toList();
        int unseenHeld = (int) unseen.stream().filter(held.heldClaimIds()::contains).count();
        GoesUpTo goesUpTo = !held.toolData() ? null : GoesUpTo.of(held.path(), held.asker(), nodeId -> authorizer.check(
                ObjectRef.of("node", nodeId), "view_structure", SubjectRef.user(user.value()),
                Consistency.fullyConsistent()));
        List<ReviewView.Group> groups = List.of();
        if (held.tools().isPresent()) {
            ToolReviewData tools = held.tools().get();
            Map<UUID, String> groupOf = new HashMap<>();
            tools.review().groups().forEach(g -> g.claimIds().forEach(id -> groupOf.put(id, g.id())));
            groups = tools.review().groups().stream()
                    .map(g -> new ReviewView.Group(g.id(), g.label(), g.claimIds(), g.withSummary())).toList();
            seen = seen.stream().map(c -> new ReviewView.Claim(c.claimId(), c.text(), c.label(), c.categories(),
                    c.sources(), c.held(), c.confidence(), c.evidence(),
                    tools.summaries().getOrDefault(c.claimId(), Optional.empty()).orElse(null),
                    groupOf.get(c.claimId()))).toList();
        }
        return new ReviewView(requestId, held.caseId(), request.taskId(), held.nodeTitle(), held.question(),
                held.status(), held.dueAt(), held.windowEndsAt(), seen, unseenHeld, held.toolData(), groups, goesUpTo);
    }

    /** The nodes a task's answer passes on its way up: its parent task's node, up to the case's origin (§8c). */
    private static List<GoesUpTo.Position> path(JdbcClient tx, UUID taskId) {
        return tx.sql("""
                        with recursive up (task_id, depth) as (
                            select parent_task_id, 1 from tasks where id = ? and parent_task_id is not null
                            union all
                            select t.parent_task_id, up.depth + 1 from up join tasks t on t.id = up.task_id
                            where t.parent_task_id is not null
                        )
                        select n.id, n.title from up
                        join tasks t on t.id = up.task_id join nodes n on n.id = t.assignee_node_id
                        order by up.depth""")
                .param(taskId)
                .query((rs, n) -> new GoesUpTo.Position(rs.getObject("id", UUID.class), rs.getString("title")))
                .list();
    }

    private record HeldForReview(UUID holdId, UUID draftId, UUID caseId, String question, String nodeTitle, String status,
            Instant dueAt, Instant windowEndsAt, Set<UUID> heldClaimIds, boolean toolData,
            List<ReviewView.Claim> claims, Map<UUID, Set<UUID>> sources, List<GoesUpTo.Position> path, String asker,
            Optional<ToolReviewData> tools) {

        HeldForReview with(List<ReviewView.Claim> claims, Map<UUID, Set<UUID>> sources) {
            return new HeldForReview(holdId, draftId, caseId, question, nodeTitle, status, dueAt, windowEndsAt, heldClaimIds,
                    toolData, claims, sources, path, asker, tools);
        }

        HeldForReview withPath(List<GoesUpTo.Position> path, String asker, Optional<ToolReviewData> tools) {
            return new HeldForReview(holdId, draftId, caseId, question, nodeTitle, status, dueAt, windowEndsAt, heldClaimIds,
                    toolData, claims, sources, path, asker, tools);
        }
    }

    /**
     * For each claim of {@code responseId} that cites tool data, the calls and passages it rests on (ADR-0025 §4).
     * Only the person who may decide on the claims sees this: the holder whose token fetched it.
     */
    private static Map<UUID, List<EvidenceView>> evidence(JdbcClient tx, UUID responseId) {
        Map<UUID, List<EvidenceView>> evidence = new HashMap<>();
        tx.sql("""
                        select e.claim_id, s.name, tc.tool, tc.arguments::text as arguments, e.quote
                        from claim_evidence e
                        join claims c on c.id = e.claim_id
                        join tool_calls tc on tc.id = e.tool_call_id
                        join mcp_servers s on s.id = tc.mcp_server_id
                        where c.response_id = ? order by c.ordinal, e.ordinal""")
                .param(responseId)
                .query((rs, n) -> evidence.computeIfAbsent(rs.getObject("claim_id", UUID.class), k -> new ArrayList<>())
                        .add(new EvidenceView(rs.getString("name"), rs.getString("tool"), rs.getString("arguments"),
                                rs.getString("quote"))))
                .list();
        return evidence;
    }

    /**
     * Sends something up as it is: a held answer under review (ADR-0022 §3), or a hybrid node's draft (ADR-0023 §2).
     * Notes attached to a question (L1) aren't an answer, so they can't be approved.
     */
    public void approve(TenantId tenant, UserId user, UUID requestId) {
        Request request = request(tenant, user, requestId);
        if (request.kind().equals("review")) {
            requireWholeAnswerReview(tenant, user, requestId);
            decide(tenant, user, requestId, ReviewDecision.APPROVE, null);
            return;
        }
        if (!request.kind().equals("approve_draft")) {
            throw new ConflictException("request " + requestId + " has no draft to approve");
        }
        signal(openQuestion(tenant, user, requestId), HumanAnswer.approval(requestId, user.value()));
    }

    /** The reviewer's statement goes up instead of the held claims (ADR-0022 §3). */
    public void rewrite(TenantId tenant, UserId user, UUID requestId, String text) {
        if (text == null || text.isBlank()) {
            throw new IllegalArgumentException("the answer is empty");
        }
        if (text.strip().length() > HoldDecision.Rewrite.MAX_TEXT) {
            throw new IllegalArgumentException("the answer is longer than " + HoldDecision.Rewrite.MAX_TEXT + " characters");
        }
        requireWholeAnswerReview(tenant, user, requestId);
        if (review(tenant, user, requestId).claims().stream().noneMatch(ReviewView.Claim::held)) {
            throw new ConflictException("you can't see any of the held statements, so there is nothing to rewrite;"
                    + " approve to send them up marked as unreviewed");
        }
        decide(tenant, user, requestId, ReviewDecision.REWRITE, text.strip());
    }

    /**
     * Decides a tool-data hold claim by claim (ADR-0025 §5): approve, rewrite as a safe summary, or withhold. Held
     * claims left out are withheld. Everything is checked here, so a mistake is a 400 rather than a decision the
     * workflow ignores; the workflow checks again when it applies it (whether the reviewer still holds the node, and
     * whether the hold is still open), because things can change in between.
     */
    public void decideClaims(TenantId tenant, UserId user, UUID requestId, List<ClaimAction> actions) {
        decideClaims(tenant, user, requestId, Map.of(), actions);
    }

    /**
     * As {@link #decideClaims(TenantId, UserId, UUID, List)}, with decisions per group of claims whose data came from
     * the same sources (ADR-0025 §8a): {@code approve}, {@code summary} or {@code withhold} by group id, overridden by a
     * claim's own action. A claim's {@code summary} sends its suggested summary as a rewrite.
     */
    public void decideClaims(TenantId tenant, UserId user, UUID requestId, Map<String, String> groups,
            List<ClaimAction> actions) {
        Request request = openReview(tenant, user, requestId);
        ToolReviewData review = transactions.inTenant(tenant, tx -> toolReview(tx, openToolHold(tx, request)));
        List<ToolReview.Choice> resolved = review.review().resolve(groups == null ? Map.of() : groups,
                (actions == null ? List.<ClaimAction>of() : actions).stream()
                        .map(a -> a == null ? null : new ToolReview.Choice(a.claimId(), a.action(), a.text()))
                        .toList());
        Set<UUID> held = review.summaries().keySet();
        if (resolved.isEmpty()) {
            throw new IllegalArgumentException("decide at least one statement; the ones you leave out are withheld");
        }
        Set<UUID> seen = new HashSet<>();
        List<ReviewDecision.ClaimDecision> decisions = new ArrayList<>();
        for (ToolReview.Choice action : resolved) {
            if (action == null || action.claimId() == null || !held.contains(action.claimId())) {
                throw new IllegalArgumentException("only the held statements can be decided");
            }
            if (!seen.add(action.claimId())) {
                throw new IllegalArgumentException("statement " + action.claimId() + " is decided twice");
            }
            String text = action.text() == null ? null : action.text().strip();
            switch (action.action() == null ? "" : action.action()) {
                case "approve", "withhold" -> {
                    if (text != null && !text.isEmpty()) {
                        throw new IllegalArgumentException("only a rewrite takes text");
                    }
                    text = null;
                }
                case "rewrite" -> {
                    if (text == null || text.isEmpty()) {
                        throw new IllegalArgumentException("a rewrite needs the summary to send instead");
                    }
                    if (text.length() > HoldDecision.Rewrite.MAX_TEXT) {
                        throw new IllegalArgumentException("a rewrite is longer than " + HoldDecision.Rewrite.MAX_TEXT
                                + " characters");
                    }
                }
                default -> throw new IllegalArgumentException("unknown action; one of approve, rewrite, withhold");
            }
            decisions.add(new ReviewDecision.ClaimDecision(action.claimId(), action.action(), text));
        }
        try {
            workflows.newWorkflowStub(TaskWorkflow.class, WorkflowIds.forTask(request.taskId()))
                    .decide(new ReviewDecision(requestId, user.value(), ReviewDecision.PER_CLAIM, null, decisions));
        } catch (WorkflowNotFoundException e) {
            throw new ConflictException("request " + requestId + " is no longer open");
        }
    }

    /**
     * Approves or withholds every held statement of a tool-data review at once, as Slack's buttons do. A rewrite needs
     * a summary per statement, so it is decided one by one.
     */
    public void decideAllClaims(TenantId tenant, UserId user, UUID requestId, String action) {
        if (!"approve".equals(action) && !"withhold".equals(action)) {
            throw new IllegalArgumentException("approve or withhold; a rewrite needs a summary per statement");
        }
        Set<UUID> held = heldToolClaims(tenant, openReview(tenant, user, requestId));
        decideClaims(tenant, user, requestId, held.stream().sorted().map(id -> new ClaimAction(id, action, null)).toList());
    }

    /** The claims an open tool-data hold keeps for this review's task; a conflict for any other review. */
    private Set<UUID> heldToolClaims(TenantId tenant, Request request) {
        return transactions.inTenant(tenant, tx -> toolReview(tx, openToolHold(tx, request))).summaries().keySet();
    }

    /** The open tool-data hold of this review's task; a conflict for any other review. */
    private static UUID openToolHold(JdbcClient tx, Request request) {
        return tx.sql("""
                        select id from holds
                        where task_id = ? and state not in ('resolved', 'released') and 'tool_data' = any (triggered)""")
                .param(request.taskId())
                .query(UUID.class)
                .optional()
                .orElseThrow(() -> new ConflictException("this review is decided as a whole: approve or rewrite"));
    }

    /**
     * A tool-data hold's claims as {@link ToolReview} groups them, from stored evidence and scopes (ADR-0025 §8a).
     *
     * @param summaries every held claim, with its suggested summary or empty
     */
    private record ToolReviewData(ToolReview review, Map<UUID, Optional<String>> summaries) {}

    private static ToolReviewData toolReview(JdbcClient tx, UUID holdId) {
        record Row(UUID claimId, String summary, ToolReview.Source source) {}
        List<Row> rows = tx.sql("""
                        select c.id, c.safe_summary, s.name,
                               (select array_agg(k.key order by k.key) from jsonb_each_text(tc.scope) k) as keys,
                               (select array_agg(k.value order by k.key) from jsonb_each_text(tc.scope) k) as vals
                        from holds h
                        join claims c on c.id = any (h.held_claim_ids)
                        left join claim_evidence e on e.claim_id = c.id
                        left join tool_calls tc on tc.id = e.tool_call_id
                        left join mcp_servers s on s.id = tc.mcp_server_id
                        where h.id = ? order by c.ordinal, e.ordinal""")
                .param(holdId)
                .query((rs, n) -> {
                    ToolReview.Source source = null;
                    if (rs.getString("name") != null) {
                        Map<String, String> scope = new LinkedHashMap<>();
                        if (rs.getArray("keys") != null) {
                            String[] keys = (String[]) rs.getArray("keys").getArray();
                            String[] values = (String[]) rs.getArray("vals").getArray();
                            for (int i = 0; i < keys.length; i++) {
                                scope.put(keys[i], values[i]);
                            }
                        }
                        source = new ToolReview.Source(rs.getString("name"), scope);
                    }
                    return new Row(rs.getObject("id", UUID.class), rs.getString("safe_summary"), source);
                })
                .list();
        Map<UUID, Optional<String>> summaries = new LinkedHashMap<>();
        Map<UUID, List<ToolReview.Source>> sources = new LinkedHashMap<>();
        for (Row row : rows) {
            summaries.putIfAbsent(row.claimId(), Optional.ofNullable(row.summary()));
            List<ToolReview.Source> claimSources = sources.computeIfAbsent(row.claimId(), k -> new ArrayList<>());
            if (row.source() != null) {
                claimSources.add(row.source());
            }
        }
        return new ToolReviewData(new ToolReview(summaries.keySet().stream()
                .map(id -> new ToolReview.HeldClaim(id, sources.get(id), summaries.get(id))).toList()), summaries);
    }

    /** Tool data is decided claim by claim, never as a whole (ADR-0025 §5). */
    private void requireWholeAnswerReview(TenantId tenant, UserId user, UUID requestId) {
        if (review(tenant, user, requestId).perClaim()) {
            throw new ConflictException("this review holds tool data and is decided claim by claim");
        }
    }

    /**
     * Sends a review decision to the waiting task. Like an answer, it is accepted only if the request is still open
     * when the workflow processes it; a hold that ended in between refuses it there.
     */
    private void decide(TenantId tenant, UserId user, UUID requestId, String decision, String text) {
        Request request = openReview(tenant, user, requestId);
        try {
            workflows.newWorkflowStub(TaskWorkflow.class, WorkflowIds.forTask(request.taskId()))
                    .decide(new ReviewDecision(requestId, user.value(), decision, text));
        } catch (WorkflowNotFoundException e) {
            throw new ConflictException("request " + requestId + " is no longer open");
        }
    }

    /** A review request sent to this user that is still open; otherwise not found (not theirs) or a conflict. */
    private Request openReview(TenantId tenant, UserId user, UUID requestId) {
        Request request = request(tenant, user, requestId);
        if (!request.kind().equals("review") || !List.of("pending", "escalated").contains(request.status())
                || !request.taskState().equals("awaiting_approval")) {
            throw new ConflictException("request " + requestId + " is no longer open");
        }
        return request;
    }

    private record Request(UUID taskId, UUID recipient, String kind, String status, String taskState) {}

    /** The request, if it was sent to this user; otherwise it doesn't exist for them. */
    private Request request(TenantId tenant, UserId user, UUID requestId) {
        return transactions.inTenant(tenant, tx -> tx.sql("""
                        select h.task_id, h.recipient_user_id, h.kind, h.status, t.state
                        from hitl_requests h join tasks t on t.id = h.task_id
                        where h.id = ?
                        """)
                .param(requestId)
                .query((rs, row) -> new Request(rs.getObject("task_id", UUID.class),
                        rs.getObject("recipient_user_id", UUID.class), rs.getString("kind"), rs.getString("status"),
                        rs.getString("state")))
                .optional()
                .filter(r -> r.recipient().equals(user.value()))
                .orElseThrow(() -> new NotFoundException("no request " + requestId)));
    }
}
