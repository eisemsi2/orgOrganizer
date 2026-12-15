package com.orgask.orchestration;

import com.orgask.authz.Authorizer;
import com.orgask.core.TenantId;
import com.orgask.core.UserId;
import com.orgask.orchestration.hold.HoldDecision;
import com.orgask.orchestration.workflow.HumanAnswer;
import com.orgask.orchestration.workflow.ReviewDecision;
import com.orgask.orchestration.workflow.ReviewVisibility;
import com.orgask.orchestration.workflow.TaskWorkflow;
import com.orgask.orchestration.workflow.WorkflowIds;
import com.orgask.persistence.TenantTransactions;
import io.temporal.client.WorkflowClient;
import io.temporal.client.WorkflowNotFoundException;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Optional;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/** A person's open questions (FR-C1) and their answers, and their decisions on held answers (ADR-0022). */
public final class HumanTaskService {

    public static final int MAX_ANSWER_LENGTH = 8000;

    private final TenantTransactions transactions;
    private final WorkflowClient workflows;
    private final ReviewVisibility visibility;

    public HumanTaskService(TenantTransactions transactions, Authorizer authorizer, WorkflowClient workflows) {
        this.transactions = Objects.requireNonNull(transactions);
        this.workflows = Objects.requireNonNull(workflows);
        this.visibility = new ReviewVisibility(authorizer);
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
            List<DraftView.Claim> claims = tx.sql("""
                            select c.text, c.label, c.categories from claims c
                            join hitl_requests h on h.draft_response_id = c.response_id
                            where h.id = ? order by c.ordinal""")
                    .param(requestId)
                    .query((rs, row) -> new DraftView.Claim(rs.getString("text"), rs.getString("label"),
                            List.of((String[]) rs.getArray("categories").getArray())))
                    .list();
            DraftView v = view.get();
            UUID draftId = tx.sql("select draft_response_id from hitl_requests where id = ?").param(requestId)
                    .query(UUID.class).single();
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
                                   n.title, r.status, r.due_at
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
                            Set.of((UUID[]) rs.getArray("held_claim_ids").getArray()), List.of(), Map.of()))
                    .optional()
                    .orElseThrow(() -> new ConflictException("request " + requestId + " is no longer open"));
            UUID draftId = row.draftId();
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
                                confidence.get(id));
                    })
                    .list();
            return row.with(claims, ReviewVisibility.sources(tx, draftId));
        });

        // SpiceDB is asked outside the transaction. The reviewer sees only claims whose sources they may view (AC10).
        Set<UUID> unseen = visibility.unseen(held.sources(), user.value());
        List<ReviewView.Claim> seen = held.claims().stream().filter(claim -> !unseen.contains(claim.claimId())).toList();
        int unseenHeld = (int) unseen.stream().filter(held.heldClaimIds()::contains).count();
        return new ReviewView(requestId, held.caseId(), request.taskId(), held.nodeTitle(), held.question(),
                held.status(), held.dueAt(), held.windowEndsAt(), seen, unseenHeld);
    }

    private record HeldForReview(UUID holdId, UUID draftId, UUID caseId, String question, String nodeTitle, String status,
            Instant dueAt, Instant windowEndsAt, Set<UUID> heldClaimIds, List<ReviewView.Claim> claims,
            Map<UUID, Set<UUID>> sources) {

        HeldForReview with(List<ReviewView.Claim> claims, Map<UUID, Set<UUID>> sources) {
            return new HeldForReview(holdId, draftId, caseId, question, nodeTitle, status, dueAt, windowEndsAt, heldClaimIds,
                    claims, sources);
        }
    }

    /**
     * Sends something up as it is: a held answer under review (ADR-0022 §3), or a hybrid node's draft (ADR-0023 §2).
     * Notes attached to a question (L1) aren't an answer, so they can't be approved.
     */
    public void approve(TenantId tenant, UserId user, UUID requestId) {
        Request request = request(tenant, user, requestId);
        if (request.kind().equals("review")) {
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
        if (review(tenant, user, requestId).claims().stream().noneMatch(ReviewView.Claim::held)) {
            throw new ConflictException("you can't see any of the held statements, so there is nothing to rewrite;"
                    + " approve to send them up marked as unreviewed");
        }
        decide(tenant, user, requestId, ReviewDecision.REWRITE, text.strip());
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
