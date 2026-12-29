package com.orgask.orchestration.workflow;

import com.orgask.authz.Authorizer;
import com.orgask.authz.Consistency;
import com.orgask.authz.ObjectRef;
import com.orgask.authz.SubjectRef;
import com.orgask.core.SensitivityLabel;
import com.orgask.core.TenantId;
import com.orgask.core.Uuid7;
import com.orgask.graph.BindingKind;
import com.orgask.graph.GraphNode;
import com.orgask.graph.NodeBinding;
import com.orgask.graph.OrgGraphQueries;
import com.orgask.llm.LlmException;
import com.orgask.llm.ReasoningEffort;
import com.orgask.llm.SecretResolver;
import com.orgask.llm.TokenUsage;
import com.orgask.orchestration.ClaimDraft;
import com.orgask.orchestration.Gap;
import com.orgask.orchestration.GapQueries;
import com.orgask.orchestration.Json;
import com.orgask.orchestration.StoredClaim;
import com.orgask.orchestration.agents.AgentAnswer;
import com.orgask.orchestration.agents.AgentAnswerer;
import com.orgask.orchestration.agents.AgentRequest;
import com.orgask.orchestration.agents.ToolAccess;
import com.orgask.orchestration.agents.ToolCallRecord;
import com.orgask.orchestration.agents.ToolCredential;
import com.orgask.orchestration.agents.ToolGrant;
import com.orgask.orchestration.agents.ToolServer;
import com.orgask.orchestration.aggregation.AggregatedAnswer;
import com.orgask.orchestration.aggregation.Aggregation;
import com.orgask.orchestration.aggregation.Aggregator;
import com.orgask.orchestration.aggregation.ChildResult;
import com.orgask.orchestration.draft.Draft;
import com.orgask.orchestration.draft.DraftAnswer;
import com.orgask.orchestration.hold.ClaimChoice;
import com.orgask.orchestration.hold.FinalAnswer;
import com.orgask.orchestration.hold.Hold;
import com.orgask.orchestration.hold.HoldDecision;
import com.orgask.orchestration.hold.HoldInput;
import com.orgask.orchestration.hold.HeldDraft;
import com.orgask.orchestration.hold.TimeoutAction;
import com.orgask.orchestration.hold.HoldPolicy;
import com.orgask.orchestration.notify.HumanTaskNotice;
import com.orgask.orchestration.notify.CaseResultNotice;
import com.orgask.orchestration.notify.CaseResultNotifier;
import com.orgask.orchestration.notify.HumanTaskNotifier;
import com.orgask.orchestration.notify.RequestClosed;
import com.orgask.orchestration.models.Aggregators;
import com.orgask.orchestration.models.LlmProviderQueries;
import com.orgask.orchestration.models.ProviderConfig;
import com.orgask.orchestration.models.Routers;
import com.orgask.orchestration.routing.Routed;
import com.orgask.orchestration.routing.Router;
import com.orgask.orchestration.routing.RoutingContext;
import com.orgask.orchestration.routing.RoutingDecision;
import com.orgask.persistence.TenantTransactions;
import io.temporal.activity.Activity;
import java.math.BigDecimal;
import java.net.URI;
import java.sql.Array;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;

/** Database, SpiceDB and notification work of the case workflows. See {@link CaseActivities}. */
public final class CaseActivitiesImpl implements CaseActivities {

    private static final String TERMINAL_STATES = "('submitted', 'declined', 'timed_out', 'cancelled')";

    private final TenantTransactions transactions;
    private final Authorizer authorizer;
    private final ReviewVisibility visibility;
    private final Routers routers;
    private final Aggregators aggregators;
    private final CaseResultNotifier results;
    private final AgentAnswerer agents;
    private final SecretResolver secrets;
    private static final Logger log = LoggerFactory.getLogger(CaseActivitiesImpl.class);
    private final HumanTaskNotifier notifier;
    private final OrgGraphQueries graph = new OrgGraphQueries();
    private final LlmProviderQueries providers = new LlmProviderQueries();
    private final HoldPolicyQueries holdPolicies = new HoldPolicyQueries();

    /** @param secrets resolves the {@code env:NAME} references of holders' tool credentials (ADR-0025 §1) */
    public CaseActivitiesImpl(TenantTransactions transactions, Authorizer authorizer, Routers routers,
            Aggregators aggregators, AgentAnswerer agents, SecretResolver secrets, HumanTaskNotifier notifier,
            CaseResultNotifier results) {
        this.secrets = Objects.requireNonNull(secrets);
        this.transactions = Objects.requireNonNull(transactions);
        this.authorizer = Objects.requireNonNull(authorizer);
        this.visibility = new ReviewVisibility(authorizer);
        this.routers = Objects.requireNonNull(routers);
        this.aggregators = Objects.requireNonNull(aggregators);
        this.agents = Objects.requireNonNull(agents);
        this.notifier = Objects.requireNonNull(notifier);
        this.results = Objects.requireNonNull(results);
    }

    // ------------------------------------------------------------------ routing

    @Override
    public RouteResult route(TaskInput input) {
        TenantId tenant = new TenantId(input.tenantId());
        // 1. Read everything routing needs, then let go of the transaction: the router may call a model.
        RoutingInput prepared = transactions.inTenant(tenant, tx -> {
            Task task = task(tx, input.taskId());
            if (task.routed()) {
                return new RoutingInput(task, null, Optional.empty());
            }
            return new RoutingInput(task, routingContext(tx, task, input), providers.routerProvider(tx));
        });
        if (prepared.context() == null) {
            return transactions.inTenant(tenant, tx -> storedRoute(tx, prepared.task()));
        }

        // 2. Decide, with no transaction open.
        Router router = routers.forProvider(prepared.routerProvider());
        Routed routed = router.route(prepared.context());
        RoutingDecision decision = routed.decision();
        Optional<String> leftOut = Optional.empty();
        if (decision instanceof RoutingDecision.Delegate delegate) {
            // Hop check (ADR-0008): a node only accepts tasks from nodes allowed to give it work. Whatever chose the
            // targets (rules or a model), every one of them is authorized here.
            List<RoutingDecision.Target> accepted = delegate.targets().stream()
                    .filter(target -> authorizer.check(ObjectRef.of("node", target.nodeId()), "accept_task_from",
                            SubjectRef.node(prepared.task().assigneeNode()), Consistency.fullyConsistent()))
                    .toList();
            if (accepted.isEmpty()) {
                RoutingDecision fallback = router.route(prepared.context().withoutCandidates()).decision();
                decision = withReason(fallback, "no chosen report accepts tasks from this node; " + fallback.reason());
            } else if (accepted.size() < delegate.targets().size()) {
                decision = new RoutingDecision.Delegate(accepted, delegate.notAsked(), delegate.reason() + "; %d refused by authorization"
                        .formatted(delegate.targets().size() - accepted.size()));
            }
            if (!accepted.isEmpty()) {
                leftOut = prepared.context().leftOut(delegate.targets().size(), accepted.size());
            }
        }

        // 3. Store, unless a retry of this activity got there first.
        Optional<String> notReached = leftOut;
        Routed chosen = new Routed(decision, routed.router(), routed.model(), routed.usage());
        return transactions.inTenant(tenant, tx -> {
            Task task = lockTask(tx, input.taskId());
            if (task.routed()) {
                return storedRoute(tx, task);
            }
            return storeRoute(tx, tenant, task, input, chosen, notReached);
        });
    }

    private RoutingContext routingContext(JdbcClient tx, Task task, TaskInput input) {
        GraphNode node = graph.node(tx, task.assigneeNode())
                .orElseThrow(() -> new IllegalStateException("task node not found: " + task.assigneeNode()));
        Set<UUID> visited = new HashSet<>(input.path());
        visited.add(node.id());
        List<GraphNode> candidates = graph.activeChildren(tx, node.id()).stream()
                .filter(child -> !visited.contains(child.id()))
                .toList();
        Map<UUID, String> charters = new HashMap<>();
        graph.charterSummary(tx, node.id()).ifPresent(summary -> charters.put(node.id(), summary));
        for (GraphNode candidate : candidates) {
            graph.charterSummary(tx, candidate.id()).ifPresent(summary -> charters.put(candidate.id(), summary));
        }
        return new RoutingContext(task.question(), task.originalQuestion(), node, graph.binding(tx, node.id()),
                graph.currentHolder(tx, node.id()), candidates, input.depth(), input.limits().maxDepth(),
                input.limits().maxFanOut(), task.asker(), charters);
    }

    private static RoutingDecision withReason(RoutingDecision decision, String reason) {
        return switch (decision) {
            case RoutingDecision.Delegate d -> new RoutingDecision.Delegate(d.targets(), d.notAsked(), reason);
            case RoutingDecision.AskHuman h -> new RoutingDecision.AskHuman(h.userId(), reason);
            case RoutingDecision.AnswerWithAgent a -> new RoutingDecision.AnswerWithAgent(reason);
            case RoutingDecision.Decline d -> new RoutingDecision.Decline(reason);
        };
    }

    /** @param leftOut what the asker is told about reports the fan-out limit left out, if it did */
    private RouteResult storeRoute(JdbcClient tx, TenantId tenant, Task task, TaskInput input, Routed routed,
            Optional<String> leftOut) {
        RoutingDecision decision = routed.decision();
        long sla = 0;
        List<UUID> children = List.of();
        UUID requestId = null;
        String action;
        String state;
        Long childDeadline = null;
        switch (decision) {
            case RoutingDecision.Delegate delegate -> {
                action = RouteResult.DELEGATE;
                state = "delegated";
                childDeadline = childDeadline(tx, task, input);
                children = new ArrayList<>();
                for (RoutingDecision.Target target : delegate.targets()) {
                    children.add(insertChildTask(tx, tenant, task, target, input.depth() + 1, childDeadline));
                }
                // Kept for the merge, which reports them as gaps of this node (ADR-0024 §3a, §3b). A part without text adds
                // nothing to the sentence about the limit, which is usually what it is about.
                List<String> notAsked = delegate.notAsked().stream().filter(part -> leftOut.isEmpty() || !part.isBlank()).toList();
                if (!notAsked.isEmpty() || leftOut.isPresent()) {
                    tx.sql("""
                                    update tasks set routing_decision = jsonb_strip_nulls(
                                        jsonb_build_object('not_asked', ?::jsonb, 'left_out', ?::text)) where id = ?
                                    """)
                            .params(Json.value(notAsked), leftOut.orElse(null), task.id()).update();
                }
            }
            case RoutingDecision.AskHuman ask -> {
                sla = humanSla(tx, task.assigneeNode(), input);
                NodeBinding binding = graph.binding(tx, task.assigneeNode());
                if (binding.kind() == BindingKind.HYBRID && binding.autonomyLevel() >= 1) {
                    // The agent drafts first, outside this transaction; the request comes with the draft (ADR-0023).
                    action = RouteResult.DRAFT_FOR_HUMAN;
                    state = "answering_local";
                    tx.sql("""
                                    update tasks set routing_decision = jsonb_build_object('recipient', ?::uuid,
                                            'autonomy_level', ?::int)
                                    where id = ?""")
                            .params(ask.userId(), binding.autonomyLevel(), task.id()).update();
                } else {
                    action = RouteResult.ASK_HUMAN;
                    state = "awaiting_human";
                    requestId = insertHumanRequest(tx, tenant, task.id(), ask.userId(), sla, "answer", null);
                }
            }
            case RoutingDecision.AnswerWithAgent agent -> {
                action = RouteResult.ANSWER_WITH_AGENT;
                state = "answering_local";
            }
            case RoutingDecision.Decline decline -> {
                action = RouteResult.DECLINE;
                state = "routing";
            }
        }
        tx.sql("""
                        update tasks
                        set routing_decision = coalesce(routing_decision, '{}') || jsonb_build_object('router', ?::text,
                                'model', ?::text, 'action', ?::text,
                                'reason', ?::text, 'sla_ms', ?::bigint, 'usage', jsonb_build_object(
                                'input_tokens', ?::bigint, 'output_tokens', ?::bigint, 'reasoning_tokens', ?::bigint)),
                            state = ?, updated_at = now()
                        where id = ?
                        """)
                .params(routed.router(), routed.model().orElse(null), action, decision.reason(), sla,
                        routed.usage().inputTokens(), routed.usage().outputTokens(), routed.usage().reasoningTokens(),
                        state, task.id())
                .update();
        audit(tx, tenant, "system", null, task.assigneeNode(), "task.routed", "task", task.id(),
                Map.of("action", action, "router", routed.router(), "reason", decision.reason()));
        return new RouteResult(action, decision.reason(), task.assigneeNode(), children, requestId, sla, childDeadline);
    }

    /**
     * The children's deadline (ADR-0022 §4): this task's deadline, less the aggregation margin, less the time the node
     * keeps back for a review. Only a node that can hold keeps time back, and only that node gets a policy snapshot.
     * "Now" is when Temporal scheduled this attempt: the same clock the workflow's deadlines are counted on.
     */
    private long childDeadline(JdbcClient tx, Task task, TaskInput input) {
        Optional<UUID> holder = graph.currentHolder(tx, task.assigneeNode());
        boolean canHold = HoldPolicy.nodeCanHold(graph.binding(tx, task.assigneeNode()).kind(), holder.isPresent(),
                holder.equals(Optional.of(task.asker())), input.depth() == 0);
        if (!canHold) {
            return input.childDeadlineEpochMillis();
        }
        HoldPolicy policy = holdPolicies.policyFor(tx, task.assigneeNode());
        long now = Activity.getExecutionContext().getInfo().getCurrentAttemptScheduledTimestamp();
        long reserved = policy.reserveMillis(true, Math.max(0, input.deadlineEpochMillis() - now));
        holdPolicies.snapshot(tx, task.id(), policy, reserved);
        return input.childDeadlineEpochMillis() - reserved;
    }

    private RouteResult storedRoute(JdbcClient tx, Task task) {
        List<UUID> children = tx.sql("select id from tasks where parent_task_id = ? order by created_at, id")
                .param(task.id()).query(UUID.class).list();
        Optional<UUID> request = tx.sql("select id from hitl_requests where task_id = ? order by created_at limit 1")
                .param(task.id()).query(UUID.class).optional();
        // A retry returns the deadline the first attempt gave the children, not one computed again.
        Long childDeadline = tx.sql("""
                        select (extract(epoch from deadline) * 1000)::bigint from tasks
                        where parent_task_id = ? order by created_at, id limit 1""")
                .param(task.id()).query(Long.class).optional().orElse(null);
        return new RouteResult(task.routingAction(), task.routingReason(), task.assigneeNode(), children,
                request.orElse(null), task.slaMillis(), childDeadline);
    }

    private static UUID insertChildTask(JdbcClient tx, TenantId tenant, Task parent, RoutingDecision.Target target,
            int depth, long deadlineEpochMillis) {
        UUID id = Uuid7.generate();
        tx.sql("""
                        insert into tasks (id, tenant_id, graph_id, case_id, parent_task_id, caller_node_id,
                                           assignee_node_id, question, depth, deadline)
                        values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                        """)
                .params(id, tenant.value(), parent.graphId(), parent.caseId(), parent.id(), parent.assigneeNode(),
                        target.nodeId(), target.question(), depth, timestamp(Instant.ofEpochMilli(deadlineEpochMillis)))
                .update();
        return id;
    }

    /**
     * @param kind          {@code answer} (a question) or {@code review} (a held answer)
     * @param draftResponse the held draft, for a review; null for a question
     */
    private static UUID insertHumanRequest(JdbcClient tx, TenantId tenant, UUID taskId, UUID recipient, long slaMillis,
            String kind, UUID draftResponse) {
        UUID id = Uuid7.generate();
        tx.sql("""
                        insert into hitl_requests (id, tenant_id, task_id, recipient_user_id, kind, draft_response_id,
                                                   channel, due_at)
                        values (?, ?, ?, ?, ?, ?, 'web', now() + make_interval(secs => ?::double precision / 1000))
                        """)
                .params(id, tenant.value(), taskId, recipient, kind, draftResponse, slaMillis)
                .update();
        return id;
    }

    /** How long a person at the node has before a reminder: the binding's SLA, else the case default (FR-C3). */
    private long humanSla(JdbcClient tx, UUID nodeId, TaskInput input) {
        return graph.binding(tx, nodeId).sla().map(Duration::toMillis).orElse(input.limits().humanSlaMillis());
    }

    // ------------------------------------------------------------------ humans

    @Override
    public void notifyHuman(UUID tenantId, UUID requestId, boolean reminder) {
        HumanTaskNotice notice = transactions.inTenant(new TenantId(tenantId), tx -> tx.sql("""
                        select h.recipient_user_id, h.due_at, h.kind, t.case_id, t.question, n.title
                        from hitl_requests h
                        join tasks t on t.id = h.task_id
                        join nodes n on n.id = t.assignee_node_id
                        where h.id = ?
                        """)
                .param(requestId)
                .query((rs, row) -> new HumanTaskNotice(tenantId, requestId, rs.getObject("recipient_user_id", UUID.class),
                        rs.getObject("case_id", UUID.class), rs.getString("title"), rs.getString("question"),
                        instant(rs, "due_at"), reminder, rs.getString("kind").equals("review")))
                .single());
        notifier.notify(notice);
    }

    @Override
    public TaskOutcome recordHumanAnswer(TaskInput input, HumanAnswer answer) {
        TenantId tenant = new TenantId(input.tenantId());
        List<RequestClosed> closed = new ArrayList<>();
        return afterCommit(closed, transactions.inTenant(tenant, tx -> {
            Task task = lockTask(tx, input.taskId());
            Optional<TaskOutcome> existing = submittedOutcome(tx, task.id());
            if (existing.isPresent()) {
                return existing.get();
            }
            record Open(String kind, UUID draftId) {}
            Optional<Open> open = tx.sql("""
                            select kind, draft_response_id from hitl_requests
                            where id = ? and task_id = ? and recipient_user_id = ? and status in ('pending', 'escalated')
                            """)
                    .params(answer.requestId(), task.id(), answer.userId())
                    .query((rs, row) -> new Open(rs.getString("kind"), rs.getObject("draft_response_id", UUID.class)))
                    .optional();
            if (open.isEmpty()) {
                return null;
            }
            Optional<UUID> draftId = Optional.ofNullable(open.get().draftId());
            UUID responseId;
            String kind;
            String producedBy;
            Map<String, String> details = new LinkedHashMap<>();
            if (answer.approve()) {
                // ADR-0023 §2: the draft itself goes up, so its claims and labels are exactly what the person saw.
                if (!open.get().kind().equals("approve_draft") || draftId.isEmpty()) {
                    return null;
                }
                // Approving sends tool-based claims up as written: only the holder whose token read them may, while
                // they still hold the node (ADR-0025 §4).
                boolean citesTools = tx.sql("""
                                select count(*) > 0 from claims where response_id = ? and sources @> '[{"type": "tool"}]'""")
                        .param(draftId.get()).query(Boolean.class).single();
                if (citesTools && !mayApproveToolData(tx, task, answer.userId())) {
                    return null;
                }
                tx.sql("""
                                update responses set status = 'submitted', submitted_at = now(), approved_by_user_id = ?
                                where id = ? and status = 'draft'""")
                        .params(answer.userId(), draftId.get()).update();
                responseId = draftId.get();
                // answer, or partial with the draft's gaps (ADR-0024 §5)
                kind = tx.sql("select kind from responses where id = ?").param(responseId).query(String.class).single();
                producedBy = "hybrid";
                details.put("draftOutcome", "approved");
            } else if (answer.text() == null || answer.text().isBlank()) {
                return null;
            } else if (answer.declined()) {
                kind = "declined";
                producedBy = "human";
                responseId = insertResponse(tx, tenant, task, kind, answer.text().strip(), producedBy, answer.userId(),
                        null, null);
                draftId.ifPresent(id -> details.put("draftOutcome", "declined"));
            } else if (draftId.isPresent()) {
                // Written with the draft (L2) or notes (L1) in front of them: derives from every draft claim.
                DraftAnswer written = DraftAnswer.written(draft(tx, task, draftId.get()), answer.text(), answer.userId());
                kind = "answer";
                producedBy = "hybrid";
                responseId = insertResponse(tx, tenant, task, kind, written.text(), producedBy, answer.userId(), null,
                        null);
                copyAutonomyLevel(tx, draftId.get(), responseId);
                insertClaims(tx, tenant, task.graphId(), responseId, written.claims());
                details.put("draftOutcome", open.get().kind().equals("approve_draft") ? "edited" : "written");
            } else {
                kind = "answer";
                producedBy = "human";
                responseId = insertResponse(tx, tenant, task, kind, answer.text().strip(), producedBy, answer.userId(),
                        null, null);
                insertClaims(tx, tenant, task.graphId(), responseId, List.of(new ClaimDraft(answer.text().strip(),
                        SensitivityLabel.INTERNAL, List.of(),
                        List.of(Map.of("type", "human", "userId", answer.userId().toString())), List.of())));
            }
            tx.sql("update hitl_requests set status = 'completed', completed_at = now() where id = ?")
                    .param(answer.requestId()).update();
            closing(tx.sql("update hitl_requests set status = 'cancelled' where task_id = ? and status in ('pending', 'escalated') returning id")
                    .param(task.id()).query(UUID.class).list(), tenant, RequestClosed.Reason.CANCELLED, closed);
            setState(tx, task.id(), kind.equals("declined") ? "declined" : "submitted");
            details.put("kind", kind);
            details.put("producedBy", producedBy);
            audit(tx, tenant, "user", answer.userId(), task.assigneeNode(), "response.submitted", "response", responseId,
                    details);
            return new TaskOutcome(task.id(), kind, responseId);
        }));
    }

    /** Whether {@code user} may let tool data up from this task: they made every call and still hold the node. */
    private boolean mayApproveToolData(JdbcClient tx, Task task, UUID user) {
        boolean fetchedByThem = tx.sql("""
                        select count(*) = 0 from tool_calls
                        where task_id = ? and outcome <> 'refused' and fetched_as_user_id <> ?""")
                .params(task.id(), user).query(Boolean.class).single();
        return fetchedByThem && graph.currentHolder(tx, task.assigneeNode()).filter(user::equals).isPresent();
    }

    /** A hybrid node's stored draft, as {@link DraftAnswer} reads it. */
    private Draft draft(JdbcClient tx, Task task, UUID draftId) {
        String title = graph.node(tx, task.assigneeNode()).orElseThrow().title();
        String text = tx.sql("select answer from responses where id = ?").param(draftId).query(String.class).single();
        List<StoredClaim> claims = tx.sql("""
                        select id, text, label, categories from claims where response_id = ? order by ordinal""")
                .param(draftId)
                .query((rs, row) -> new StoredClaim(rs.getObject("id", UUID.class), rs.getString("text"),
                        SensitivityLabel.fromDbValue(rs.getString("label")), textArray(rs.getArray("categories"))))
                .list();
        return new Draft(title, text, claims);
    }

    private static void copyAutonomyLevel(JdbcClient tx, UUID fromResponse, UUID toResponse) {
        tx.sql("update responses set autonomy_level = (select autonomy_level from responses where id = ?) where id = ?")
                .params(fromResponse, toResponse).update();
    }

    @Override
    public Escalation escalate(TaskInput input, int attempt) {
        TenantId tenant = new TenantId(input.tenantId());
        return transactions.inTenant(tenant, tx -> {
            Task task = lockTask(tx, input.taskId());
            record Pending(UUID id, UUID recipient, String kind, UUID draftId) {}
            Optional<Pending> pending = tx.sql("""
                            select id, recipient_user_id, kind, draft_response_id from hitl_requests
                            where task_id = ? and status = 'pending' order by created_at desc limit 1
                            """)
                    .param(task.id())
                    .query((rs, row) -> new Pending(rs.getObject("id", UUID.class),
                            rs.getObject("recipient_user_id", UUID.class), rs.getString("kind"),
                            rs.getObject("draft_response_id", UUID.class)))
                    .optional();
            Optional<Map.Entry<UUID, UUID>> open = pending.map(p -> Map.entry(p.id(), p.recipient()));
            // A held answer's review (ADR-0022): the task delegated, so its routing SLA is 0; use the node's.
            Optional<UUID> draft = tx.sql("select draft_response_id from holds where task_id = ?")
                    .param(task.id()).query(UUID.class).optional();
            // What shows tool data is only ever its holder's (ADR-0025 §4): a tool-data hold, or a draft or notes
            // attached after a tool returned data. Remind them; never hand it to anyone else, who would see what
            // their token read. A plain question, or a draft from tools that read nothing, escalates as usual.
            boolean toolHold = tx.sql("select exists (select 1 from holds where task_id = ? and 'tool_data' = any (triggered))")
                    .param(task.id()).query(Boolean.class).single()
                    || pending.map(Pending::draftId).isPresent()
                            && tx.sql("select " + READ_TOOL_DATA).param(task.id()).query(Boolean.class).single();
            long sla = draft.isPresent() ? humanSla(tx, task.assigneeNode(), input) : task.slaMillis();
            if (attempt == 0 && open.isPresent()) {
                tx.sql("update hitl_requests set due_at = now() + make_interval(secs => ?::double precision / 1000) where id = ?")
                        .params(sla, open.get().getKey()).update();
                audit(tx, tenant, "system", null, task.assigneeNode(), "task.reminded", "task", task.id(), Map.of());
                return new Escalation(open.get().getKey(), true, sla);
            }
            if (toolHold) {
                return Escalation.exhausted();
            }
            if (attempt <= 1) {
                Optional<UUID> parentHolder = holderAbove(tx, task, open.map(Map.Entry::getValue));
                if (parentHolder.isPresent()
                        && open.map(Map.Entry::getValue).filter(parentHolder.get()::equals).isEmpty()) {
                    Optional<UUID> already = tx.sql("select id from hitl_requests where task_id = ? and recipient_user_id = ?")
                            .params(task.id(), parentHolder.get()).query(UUID.class).optional();
                    if (already.isPresent()) {
                        return new Escalation(already.get(), false, sla);
                    }
                    // Not a close (#17): the original recipient can still answer until someone does.
                    tx.sql("update hitl_requests set status = 'escalated' where task_id = ? and status = 'pending'")
                            .param(task.id()).update();
                    // A hybrid node's request keeps its kind and draft (ADR-0023 AC7): the manager sees what the
                    // holder saw.
                    String kind = draft.isPresent() ? "review" : pending.map(Pending::kind).orElse("answer");
                    UUID attached = draft.isPresent() ? draft.get() : pending.map(Pending::draftId).orElse(null);
                    UUID requestId = insertHumanRequest(tx, tenant, task.id(), parentHolder.get(), sla, kind, attached);
                    if (draft.isEmpty()) {
                        setState(tx, task.id(), "escalated");   // a held task stays awaiting_approval
                    } else {
                        // Only now is the hold escalated: a reminder isn't one, and a tool hold never is (#14).
                        tx.sql("update holds set state = 'escalated' where task_id = ? and state = 'awaiting_review'")
                                .param(task.id()).update();
                    }
                    audit(tx, tenant, "system", null, task.assigneeNode(), "task.escalated", "task", task.id(),
                            Map.of("to", parentHolder.get().toString()));
                    return new Escalation(requestId, false, sla);
                }
            }
            return Escalation.exhausted();
        });
    }

    // ------------------------------------------------------------------ requests closed without their recipient (#17)

    private static void closing(List<UUID> requestIds, TenantId tenant, RequestClosed.Reason reason,
            List<RequestClosed> closed) {
        requestIds.forEach(id -> closed.add(new RequestClosed(tenant.value(), id, reason)));
    }

    /** Tells the notifier about requests closed in a transaction that has committed: chat calls hold no connection. */
    private <T> T afterCommit(List<RequestClosed> closed, T result) {
        notifyClosed(closed);
        return result;
    }

    /** Best effort: the change is committed; a message that keeps its buttons still answers "no longer open". */
    private void notifyClosed(List<RequestClosed> closed) {
        for (RequestClosed request : closed) {
            try {
                notifier.closed(request);
            } catch (RuntimeException e) {
                log.warn("Could not update the message for request {} ({})", request.requestId(), e.toString());
            }
        }
    }

    /**
     * Who a late task escalates to: the nearest holder above its node who isn't the asker and isn't who already has
     * it (#22). Nodes nobody holds are passed over, and so is someone holding two levels (an acting role); the asker is
     * never asked their own question, as in routing. The walk never leaves the graph: a private root has no parent.
     * Empty when nobody qualifies: the task then stays with whoever has it.
     */
    private Optional<UUID> holderAbove(JdbcClient tx, Task task, Optional<UUID> lateRecipient) {
        Optional<UUID> node = graph.node(tx, task.assigneeNode()).map(GraphNode::parentId);
        // The graph has no cycles (a DB trigger refuses them); the bound only guards against a broken row.
        for (int hops = 0; node.isPresent() && hops < 64; hops++) {
            Optional<UUID> holder = graph.currentHolder(tx, node.get());
            if (holder.isPresent() && !holder.get().equals(task.asker()) && !holder.equals(lateRecipient)) {
                return holder;
            }
            node = graph.node(tx, node.get()).map(GraphNode::parentId);
        }
        return Optional.empty();
    }

    // ------------------------------------------------------------------ agents

    @Override
    public TaskOutcome answerWithAgent(TaskInput input) {
        return answerWithAgent(input, false).submitted();
    }

    @Override
    public AggregateResult answerWithAgentForReview(TaskInput input) {
        return answerWithAgent(input, true);
    }

    /**
     * The agent answers with no transaction open, then its answer is stored. Claims that cite tool data never go up
     * unreviewed (ADR-0025 §4): with {@code mayHold} they are held for the holder whose token fetched them; without
     * it (a task started before tool holds), or when that person no longer holds the node, they are withheld at once.
     */
    private AggregateResult answerWithAgent(TaskInput input, boolean mayHold) {
        TenantId tenant = new TenantId(input.tenantId());
        record Prepared(Optional<AggregateResult> done, AgentRequest request) {}
        Prepared prepared = transactions.inTenant(tenant, tx -> {
            Task task = task(tx, input.taskId());
            Optional<AggregateResult> existing = aggregated(tx, task, input);
            if (existing.isPresent()) {
                return new Prepared(existing, null);
            }
            return new Prepared(Optional.empty(), agentRequest(tx, input, task));
        });
        if (prepared.done().isPresent()) {
            return prepared.done().get();
        }

        AgentAnswer answer = agents.answer(prepared.request());

        return transactions.inTenant(tenant, tx -> {
            Task task = lockTask(tx, input.taskId());
            Optional<AggregateResult> existing = aggregated(tx, task, input);
            if (existing.isPresent()) {
                return existing.get();
            }
            insertToolCalls(tx, tenant, task.id(), answer.toolCalls());
            List<ClaimDraft> claims = answer.declined() ? List.of() : agentClaims(task, answer);
            Set<Integer> held = heldForToolData(answer, claims);
            if (!held.isEmpty()) {
                return holdToolClaims(tx, tenant, task, input, answer, claims, held, mayHold);
            }
            String kind = answer.kind();
            UUID responseId = insertResponse(tx, tenant, task, kind, answer.text(), "agent", null,
                    answer.confidence().orElse(null), answer.model().orElse(null), false, gapsJson(answer.gaps()));
            recordCost(tx, responseId, answer.usage());
            insertClaims(tx, tenant, task.graphId(), responseId, claims);
            setState(tx, task.id(), answer.declined() ? "declined" : "submitted");
            audit(tx, tenant, "agent", null, task.assigneeNode(), "response.submitted", "response", responseId,
                    Map.of("kind", kind, "producedBy", "agent"));
            return AggregateResult.wentUp(new TaskOutcome(task.id(), kind, responseId));
        });
    }

    /**
     * Indexes of the claims a {@code tool_data} hold holds: once any tool call returned data, every claim, cited or not
     * (Q18, decided 2026-12-26). The model chooses what it cites, so a claim without a citation may still repeat what
     * the tools read. Without tool data, none.
     */
    private static Set<Integer> heldForToolData(AgentAnswer answer, List<ClaimDraft> claims) {
        return !answer.readToolData() ? Set.of()
                : IntStream.range(0, claims.size()).boxed().collect(Collectors.toSet());
    }

    /** The SQL condition for "this task read tool data", as {@link ToolCallRecord#returnedData()}; binds the task id. */
    private static final String READ_TOOL_DATA = """
            exists (select 1 from tool_calls where task_id = ? and outcome in ('ok', 'error') and btrim(output) <> '')""";

    /**
     * Stores the agent's answer as a draft nobody above can read and holds its tool-based claims (ADR-0025 §4): the
     * hold's only reviewer is the holder whose token fetched the data, who must still hold the node. If there is no
     * such person, or the task can't wait for a review, the claims are withheld at once and the rest goes up.
     */
    private AggregateResult holdToolClaims(JdbcClient tx, TenantId tenant, Task task, TaskInput input,
            AgentAnswer answer, List<ClaimDraft> claims, Set<Integer> toolClaims, boolean mayHold) {
        UUID draftId = insertResponse(tx, tenant, task, answer.kind(), answer.text(), "agent", null,
                answer.confidence().orElse(null), answer.model().orElse(null), true, gapsJson(answer.gaps()));
        recordCost(tx, draftId, answer.usage());
        List<UUID> claimIds = insertClaims(tx, tenant, task.graphId(), draftId, claims);
        insertEvidence(tx, tenant, claimIds, answer.evidence());
        // Suggested safe versions, for the holder's review only (ADR-0025 §8b). What goes up is always new claims.
        for (AgentAnswer.Summary summary : answer.summaries()) {
            tx.sql("update claims set safe_summary = ? where id = ?")
                    .params(summary.text(), claimIds.get(summary.claimIndex())).update();
        }

        Set<UUID> fetchedBy = answer.toolCalls().stream()
                .map(ToolCallRecord::fetchedAsUserId)
                .filter(Objects::nonNull)
                .collect(Collectors.toSet());
        Optional<UUID> holder = graph.currentHolder(tx, task.assigneeNode());
        if (!mayHold || fetchedBy.size() != 1 || holder.isEmpty() || !fetchedBy.contains(holder.get())) {
            String nodeTitle = graph.node(tx, task.assigneeNode()).map(GraphNode::title).orElseThrow();
            HeldDraft draft = new HeldDraft(answer.kind(), answer.text(), claims, toolClaims, nodeTitle, answer.gaps());
            FinalAnswer withheld = FinalAnswer.unreviewed(draft, claimIds, FinalAnswer.Unreviewed.NO_REVIEWER);
            UUID finalId = supersede(tx, tenant, task, draftId, withheld, null);
            setState(tx, task.id(), withheld.kind().equals("declined") ? "declined" : "submitted");
            audit(tx, tenant, "system", null, task.assigneeNode(), "response.submitted", "response", finalId,
                    Map.of("kind", withheld.kind(), "producedBy", "agent", "withheldToolClaims",
                            Integer.toString(toolClaims.size())));
            return AggregateResult.wentUp(new TaskOutcome(task.id(), withheld.kind(), finalId));
        }

        UUID reviewer = holder.get();
        UUID holdId = Uuid7.generate();
        tx.sql("""
                        insert into holds (id, tenant_id, task_id, draft_response_id, triggered, held_claim_ids,
                                           on_timeout, window_ends_at)
                        values (?, ?, ?, ?, '{tool_data}', ?::uuid[], 'withhold_held', ?)""")
                .params(holdId, tenant.value(), task.id(), draftId,
                        uuidArray(toolClaims.stream().sorted().map(claimIds::get).toList()),
                        timestamp(Instant.ofEpochMilli(input.deadlineEpochMillis())))
                .update();
        long sla = humanSla(tx, task.assigneeNode(), input);
        UUID requestId = insertHumanRequest(tx, tenant, task.id(), reviewer, sla, "review", draftId);
        tx.sql("update holds set state = 'awaiting_review' where id = ?").param(holdId).update();
        setState(tx, task.id(), "awaiting_approval");
        audit(tx, tenant, "system", null, task.assigneeNode(), "response.held", "hold", holdId, Map.of(
                "triggered", "TOOL_DATA", "heldClaims", Integer.toString(toolClaims.size()),
                "onTimeout", TimeoutAction.WITHHOLD_HELD.name()));
        return AggregateResult.held(holdId, requestId, sla, TimeoutAction.WITHHOLD_HELD.name());
    }

    @Override
    public UUID draftWithAgent(TaskInput input) {
        TenantId tenant = new TenantId(input.tenantId());
        record Prepared(Optional<UUID> done, AgentRequest request) {}
        Prepared prepared = transactions.inTenant(tenant, tx -> {
            Task task = task(tx, input.taskId());
            Optional<UUID> existing = firstRequest(tx, task.id());
            return existing.isPresent() ? new Prepared(existing, null)
                    : new Prepared(Optional.empty(), agentRequest(tx, input, task));
        });
        if (prepared.done().isPresent()) {
            return prepared.done().get();
        }

        // The model runs with no transaction open; a retry that finds the request already made returns it.
        AgentAnswer answer = agents.answer(prepared.request());

        return transactions.inTenant(tenant, tx -> {
            Task task = lockTask(tx, input.taskId());
            Optional<UUID> existing = firstRequest(tx, task.id());
            if (existing.isPresent()) {
                return existing.get();
            }
            record Routed(UUID recipient, int level) {}
            Routed routed = tx.sql("""
                            select (routing_decision ->> 'recipient')::uuid as recipient,
                                   (routing_decision ->> 'autonomy_level')::int as level
                            from tasks where id = ?""")
                    .param(task.id())
                    .query((rs, row) -> new Routed(rs.getObject("recipient", UUID.class), rs.getInt("level")))
                    .single();

            // Kept even when the agent declined: its cost, and the feedback record (FR-C5). Never sent up as it is.
            // A partial draft keeps its gaps: approving or releasing it sends them up with it (ADR-0024 §5).
            insertToolCalls(tx, tenant, task.id(), answer.toolCalls());
            String kind = answer.kind();
            UUID draftId = insertResponse(tx, tenant, task, kind, answer.text(), "hybrid", null,
                    answer.confidence().orElse(null), answer.model().orElse(null), true, gapsJson(answer.gaps()));
            tx.sql("update responses set autonomy_level = ? where id = ?").params(routed.level(), draftId).update();
            recordCost(tx, draftId, answer.usage());
            boolean usable = !answer.declined();
            if (usable) {
                List<ClaimDraft> claims = agentClaims(task, answer);
                List<UUID> claimIds = insertClaims(tx, tenant, task.graphId(), draftId, claims);
                insertEvidence(tx, tenant, claimIds, answer.evidence());
                // Tool data is shown only to the holder whose token read it (ADR-0025 §4). If that isn't who the
                // request goes to, the draft isn't shown: they get the plain question. Every claim counts once a
                // tool returned data (Q18), cited or not.
                if (answer.readToolData()) {
                    Set<UUID> fetchedBy = answer.toolCalls().stream().map(ToolCallRecord::fetchedAsUserId)
                            .filter(Objects::nonNull).collect(Collectors.toSet());
                    usable = fetchedBy.equals(Set.of(routed.recipient()))
                            && graph.currentHolder(tx, task.assigneeNode()).filter(routed.recipient()::equals).isPresent();
                }
            }

            String requestKind = usable && routed.level() >= 2 ? "approve_draft" : "answer";
            UUID attached = usable ? draftId : null;
            UUID requestId = insertHumanRequest(tx, tenant, task.id(), routed.recipient(), task.slaMillis(),
                    requestKind, attached);
            setState(tx, task.id(), "awaiting_human");
            audit(tx, tenant, "agent", null, task.assigneeNode(), "response.drafted", "response", draftId,
                    Map.of("kind", kind, "autonomyLevel", String.valueOf(routed.level()), "request", requestKind));
            return requestId;
        });
    }

    private AgentRequest agentRequest(JdbcClient tx, TaskInput input, Task task) {
        GraphNode node = graph.node(tx, task.assigneeNode()).orElseThrow();
        NodeBinding binding = graph.binding(tx, node.id());
        Optional<ProviderConfig> provider = binding.llmProviderId().flatMap(id -> providers.provider(tx, id));
        return new AgentRequest(input.tenantId(), task.caseId(), task.id(), node.id(), node.title(),
                graph.charterSummary(tx, node.id()), binding.model(), provider, task.question(), toolAccess(tx, node.id()),
                // The column's check allows only ReasoningEffort's wire values (V17).
                binding.reasoningEffort().map(effort -> ReasoningEffort.valueOf(effort.toUpperCase(Locale.ROOT))));
    }

    /**
     * The tools a node's agent may use now (ADR-0025 §1): only grants made by the node's current holder (not a
     * delegate), on servers that take a user token, with that holder's own credential. No holder, no tools. A
     * credential that has expired or whose secret can't be resolved leaves that server out; the agent then answers
     * from its charter, as it would with no tools.
     */
    private List<ToolAccess> toolAccess(JdbcClient tx, UUID nodeId) {
        Optional<UUID> holder = graph.currentHolder(tx, nodeId);
        if (holder.isEmpty()) {
            return List.of();
        }
        record Row(UUID serverId, String name, String endpoint, List<String> tools, String label, String secretRef) {}
        List<Row> rows = tx.sql("""
                        select s.id, s.name, s.endpoint, nt.allowed_tools, nt.label, uc.secret_ref
                        from node_tools nt
                        join mcp_servers s on s.id = nt.mcp_server_id
                        join user_credentials uc on uc.mcp_server_id = s.id and uc.user_id = nt.granted_by
                        where nt.node_id = ? and nt.granted_by = ?
                          and s.auth_kind = 'user_token' and s.transport = 'streamable_http'
                          and (uc.expires_at is null or uc.expires_at > now())
                        order by s.name""")
                .params(nodeId, holder.get())
                .query((rs, n) -> new Row(rs.getObject("id", UUID.class), rs.getString("name"), rs.getString("endpoint"),
                        List.of((String[]) rs.getArray("allowed_tools").getArray()), rs.getString("label"),
                        rs.getString("secret_ref")))
                .list();
        List<ToolAccess> accesses = new ArrayList<>();
        for (Row row : rows) {
            if (!ToolCredential.allowedReference(row.secretRef())) {
                // Checked again here: a row may predate the rule or come from SQL. Never resolved, so never sent.
                log.warn("Tool server {} left out for node {}: its credential reference isn't {}*", row.name(), nodeId,
                        ToolCredential.REFERENCE_PREFIX);
                continue;
            }
            try {
                ToolServer server = new ToolServer(row.serverId(), row.name(), endpoint(row.endpoint()),
                        serverHeaders(tx, row.serverId()));
                ToolGrant grant = new ToolGrant(row.serverId(), row.name(), Set.copyOf(row.tools()),
                        grantScopes(tx, nodeId, row.serverId()), SensitivityLabel.fromDbValue(row.label()));
                ToolCredential credential = new ToolCredential(secrets.resolve(row.secretRef()).reveal());
                accesses.add(new ToolAccess(server, grant, holder.get(), credential));
            } catch (LlmException | IllegalArgumentException e) {
                // The message names a reference or a rule, never a secret.
                log.warn("Tool server {} left out for node {}: {}", row.name(), nodeId, e.getMessage());
            }
        }
        return accesses;
    }

    /** Parses an endpoint without echoing it: a malformed URL may carry credentials, and the message gets logged. */
    private static URI endpoint(String text) {
        try {
            return new URI(text);
        } catch (java.net.URISyntaxException e) {
            throw new IllegalArgumentException("the tool server endpoint is not a valid URL");
        }
    }

    /** {@code mcp_servers.config.headers}: extra request headers, never secrets (ADR-0025 §6). */
    private static Map<String, String> serverHeaders(JdbcClient tx, UUID serverId) {
        Map<String, String> headers = new LinkedHashMap<>();
        tx.sql("""
                        select h.key, h.value from mcp_servers s,
                             jsonb_each_text(case when jsonb_typeof(s.config -> 'headers') = 'object'
                                                  then s.config -> 'headers' else '{}'::jsonb end) h
                        where s.id = ?""")
                .param(serverId)
                .query((rs, n) -> headers.put(rs.getString("key"), rs.getString("value")))
                .list();
        return headers;
    }

    /** {@code node_tools.allowed_scopes}, a list of string maps (checked by {@code node_tool_scopes_valid}). */
    private static List<Map<String, String>> grantScopes(JdbcClient tx, UUID nodeId, UUID serverId) {
        Map<Long, Map<String, String>> scopes = new java.util.TreeMap<>();
        tx.sql("""
                        select e.n, kv.key, kv.value
                        from node_tools nt, jsonb_array_elements(nt.allowed_scopes) with ordinality as e(scope, n),
                             jsonb_each_text(e.scope) kv
                        where nt.node_id = ? and nt.mcp_server_id = ?""")
                .params(nodeId, serverId)
                .query((rs, n) -> scopes.computeIfAbsent(rs.getLong("n"), k -> new LinkedHashMap<>())
                        .put(rs.getString("key"), rs.getString("value")))
                .list();
        return List.copyOf(scopes.values());
    }

    /** Stores the quotes the claims cite (ADR-0025 §3), for the review; the database re-checks each against its call. */
    private static void insertEvidence(JdbcClient tx, TenantId tenant, List<UUID> claimIds,
            List<AgentAnswer.Evidence> evidence) {
        Map<Integer, Integer> ordinals = new HashMap<>();
        for (AgentAnswer.Evidence quote : evidence) {
            int ordinal = ordinals.merge(quote.claimIndex(), 1, Integer::sum);
            tx.sql("insert into claim_evidence (tenant_id, claim_id, ordinal, tool_call_id, quote) values (?, ?, ?, ?, ?)")
                    .params(tenant.value(), claimIds.get(quote.claimIndex()), ordinal, quote.toolCallId(), quote.quote())
                    .update();
        }
    }

    /**
     * Records an answer's tool calls (ADR-0025 §3), in the transaction that stores the answer: a retried activity
     * whose earlier attempt rolled back left none, and one that committed returns before calling this.
     */
    private static void insertToolCalls(JdbcClient tx, TenantId tenant, UUID taskId, List<ToolCallRecord> calls) {
        for (ToolCallRecord call : calls) {
            tx.sql("""
                            insert into tool_calls (id, tenant_id, task_id, ordinal, mcp_server_id, tool, arguments,
                                                    outcome, fetched_as_user_id, output, output_chars, truncated, label,
                                                    scope)
                            values (?, ?, ?, ?, ?, ?, ?::jsonb, ?, ?, ?, ?, ?, ?, ?::jsonb)""")
                    .params(call.id(), tenant.value(), taskId, call.ordinal(), call.serverId(), call.tool(),
                            Json.value(call.arguments()), call.outcome().dbValue(), call.fetchedAsUserId(),
                            call.output(), call.outputChars(), call.truncated(), call.label().dbValue(),
                            call.scope().isEmpty() ? null : Json.object(call.scope()))
                    .update();
        }
    }

    /** The agent's claims; an answer without any is one internal claim, so every answer carries a label. */
    private static List<ClaimDraft> agentClaims(Task task, AgentAnswer answer) {
        return answer.claims().isEmpty()
                ? List.of(new ClaimDraft(answer.text(), SensitivityLabel.INTERNAL, List.of(),
                        List.of(Map.of("type", "agent", "nodeId", task.assigneeNode().toString())), List.of()))
                : answer.claims();
    }

    private static Optional<UUID> firstRequest(JdbcClient tx, UUID taskId) {
        return tx.sql("select id from hitl_requests where task_id = ? order by created_at, id limit 1")
                .param(taskId).query(UUID.class).optional();
    }

    // ------------------------------------------------------------------ endings

    @Override
    public TaskOutcome decline(TaskInput input, String reason) {
        transactions.runInTenant(new TenantId(input.tenantId()), tx -> setState(tx, input.taskId(), "declined"));
        return TaskOutcome.withoutResponse(input.taskId(), "declined");
    }

    @Override
    public TaskOutcome timeOut(TaskInput input) {
        TenantId tenant = new TenantId(input.tenantId());
        List<RequestClosed> closed = new ArrayList<>();
        return afterCommit(closed, transactions.inTenant(tenant, tx -> {
            Task task = lockTask(tx, input.taskId());
            Optional<TaskOutcome> existing = submittedOutcome(tx, task.id());
            if (existing.isPresent()) {
                return existing.get();
            }
            closing(tx.sql("update hitl_requests set status = 'expired' where task_id = ? and status in ('pending', 'escalated') returning id")
                    .param(task.id()).query(UUID.class).list(), tenant, RequestClosed.Reason.EXPIRED, closed);
            // ADR-0023 §3: an L2 draft nobody approved goes up as it is, marked. L1 notes never go up.
            Optional<UUID> draftId = tx.sql("""
                            select draft_response_id from hitl_requests
                            where task_id = ? and kind = 'approve_draft' order by created_at limit 1""")
                    .param(task.id()).query(UUID.class).optional();
            if (draftId.isEmpty()) {
                setState(tx, task.id(), "timed_out");
                return TaskOutcome.withoutResponse(task.id(), "timed_out");
            }
            Draft draft = draft(tx, task, draftId.get());
            // After tool data, none of the draft's claims go up unreviewed, cited or not (Q18).
            boolean readToolData = tx.sql("select " + READ_TOOL_DATA).param(task.id()).query(Boolean.class).single();
            Set<Integer> toolIndexes = !readToolData ? Set.of()
                    : IntStream.range(0, draft.claims().size()).boxed().collect(Collectors.toSet());
            DraftAnswer released = DraftAnswer.released(draft, toolIndexes);
            record Model(BigDecimal confidence, String model) {}
            Model model = tx.sql("select confidence, model from responses where id = ?").param(draftId.get())
                    .query((rs, row) -> new Model(rs.getBigDecimal("confidence"), rs.getString("model"))).single();
            // A partial draft goes up partial, with its gaps (ADR-0024 §5); left-out tool claims are a withheld gap.
            List<Gap> gaps = new ArrayList<>(GapQueries.of(tx, draftId.get()));
            if (!toolIndexes.isEmpty()) {
                // Nobody decided (#16): say so, rather than "withheld by their reviewer".
                gaps.add(Gap.of(draft.nodeTitle(), Gap.Reason.WITHHELD, (toolIndexes.size() == 1 ? "1 statement"
                        : toolIndexes.size() + " statements") + " not reviewed before the deadline, so withheld"));
            }
            if (released.claims().isEmpty()) {
                UUID declinedId = insertResponse(tx, tenant, task, "declined",
                        gaps.getLast().text() + ".", "agent", null, null, null, false, gapsJson(gaps));
                setState(tx, task.id(), "declined");
                audit(tx, tenant, "system", null, task.assigneeNode(), "response.submitted", "response", declinedId,
                        Map.of("kind", "declined", "producedBy", "agent", "draftOutcome", "released"));
                return new TaskOutcome(task.id(), "declined", declinedId);
            }
            String kind = gaps.isEmpty() ? "answer" : "partial";
            UUID responseId = insertResponse(tx, tenant, task, kind, released.text(), "agent", null,
                    model.confidence(), model.model(), false, gapsJson(gaps));
            copyAutonomyLevel(tx, draftId.get(), responseId);
            insertClaims(tx, tenant, task.graphId(), responseId, released.claims());
            setState(tx, task.id(), "submitted");
            audit(tx, tenant, "system", null, task.assigneeNode(), "response.submitted", "response", responseId,
                    Map.of("kind", kind, "producedBy", "agent", "draftOutcome", "released"));
            return new TaskOutcome(task.id(), kind, responseId);
        }));
    }

    @Override
    public void closeUnfinished(UUID tenantId, List<UUID> taskIds, String state) {
        if (!state.equals("timed_out") && !state.equals("cancelled")) {
            throw new IllegalArgumentException("unexpected state " + state);
        }
        List<RequestClosed> closed = new ArrayList<>();
        transactions.runInTenant(new TenantId(tenantId), tx -> {
            List<UUID> subtree = tx.sql("""
                            with recursive subtree as (
                                select id from tasks where id = any (?::uuid[])
                                union all
                                select t.id from tasks t join subtree s on t.parent_task_id = s.id
                            )
                            select id from subtree
                            """)
                    .param(uuidArray(taskIds))
                    .query(UUID.class).list();
            tx.sql("update tasks set state = ?, updated_at = now() where id = any (?::uuid[]) and state not in " + TERMINAL_STATES)
                    .params(state, uuidArray(subtree)).update();
            closing(tx.sql("update hitl_requests set status = 'expired' where task_id = any (?::uuid[]) and status in ('pending', 'escalated') returning id")
                    .param(uuidArray(subtree)).query(UUID.class).list(), new TenantId(tenantId),
                    state.equals("cancelled") ? RequestClosed.Reason.STOPPED : RequestClosed.Reason.EXPIRED, closed);
        });
        notifyClosed(closed);
    }

    @Override
    public TaskOutcome aggregate(TaskInput input) {
        return aggregate(input, false).submitted();
    }

    @Override
    public AggregateResult aggregateForReview(TaskInput input) {
        return aggregate(input, true);
    }

    /** @param mayHold false for workflows started before ADR-0022, which can't wait for a review */
    private AggregateResult aggregate(TaskInput input, boolean mayHold) {
        TenantId tenant = new TenantId(input.tenantId());
        // 1. Read the children's results, then let go of the transaction: aggregation may call a model.
        record Prepared(Optional<AggregateResult> done, String question, List<ChildResult> children,
                List<Gap> ownGaps, Optional<ProviderConfig> provider) {}
        Prepared prepared = transactions.inTenant(tenant, tx -> {
            Task task = lockTask(tx, input.taskId());
            Optional<AggregateResult> existing = aggregated(tx, task, input);
            if (existing.isPresent()) {
                return new Prepared(existing, null, List.of(), List.of(), Optional.empty());
            }
            setState(tx, task.id(), "aggregating");
            return new Prepared(Optional.empty(), task.question(), childResults(tx, task.id()), ownGaps(tx, task.id()),
                    providers.routerProvider(tx));
        });
        if (prepared.done().isPresent()) {
            return prepared.done().get();
        }

        // 2. Aggregate, with no transaction open (ADR-0021).
        Aggregation aggregation = aggregators.aggregate(prepared.provider(), prepared.question(), prepared.children())
                .withOwnGaps(prepared.ownGaps());
        AggregatedAnswer aggregated = aggregation.answer();

        // 3. Store, unless a retry of this activity got there first.
        return transactions.inTenant(tenant, tx -> {
            Task task = lockTask(tx, input.taskId());
            Optional<AggregateResult> existing = aggregated(tx, task, input);
            if (existing.isPresent()) {
                return existing.get();
            }
            // 4. Hold? Code decides, from the policy the task routed with (ADR-0022 §1, §2). Someone must be there to
            // review: if the node lost its holder since routing, the answer goes up with the conflict marked. Nor the
            // asker, if the node passed to them since routing (#28): they see the conflict in their answer.
            if (mayHold) {
                Optional<Hold> hold = holdPolicies.snapshotOf(tx, task.id())
                        .flatMap(policy -> policy.check(HoldInput.of(aggregated)));
                Optional<UUID> reviewer = graph.currentHolder(tx, task.assigneeNode())
                        .filter(holder -> !holder.equals(task.asker()));
                if (hold.isPresent() && reviewer.isPresent()) {
                    return hold(tx, tenant, task, input, aggregation, hold.get(), reviewer.get());
                }
            }
            UUID responseId = insertResponse(tx, tenant, task, aggregated.kind(), aggregated.text(), "system",
                    null, null, aggregation.model().orElse(null), false, gapsJson(aggregated.gaps()));
            aggregation.usage().ifPresent(usage -> recordCost(tx, responseId, usage));
            insertClaims(tx, tenant, task.graphId(), responseId, aggregated.claims());
            setState(tx, task.id(), aggregated.kind().equals("declined") ? "declined" : "submitted");
            Map<String, String> details = new LinkedHashMap<>();
            details.put("kind", aggregated.kind());
            details.put("producedBy", "system");
            details.put("aggregator", aggregation.aggregator());
            aggregation.fallback().ifPresent(why -> details.put("fallback", why));
            audit(tx, tenant, "system", null, task.assigneeNode(), "response.submitted", "response", responseId, details);
            return AggregateResult.wentUp(new TaskOutcome(task.id(), aggregated.kind(), responseId));
        });
    }

    /**
     * What this node's routing left open, as gaps of this node: parts of the question nobody was asked about, and that
     * reports were left out because of the fan-out limit (ADR-0024 §3a, §3b).
     */
    private static List<Gap> ownGaps(JdbcClient tx, UUID taskId) {
        List<Gap> gaps = new ArrayList<>(tx.sql("""
                        select n.title, part.text
                        from tasks t
                        join nodes n on n.id = t.assignee_node_id
                        cross join lateral jsonb_array_elements_text(t.routing_decision -> 'not_asked')
                                with ordinality as part (text, position)
                        where t.id = ?
                        order by part.position""")
                .param(taskId)
                .query((rs, row) -> Gap.of(rs.getString("title"), Gap.Reason.NOT_ASKED, rs.getString("text")))
                .list());
        tx.sql("""
                        select n.title, t.routing_decision ->> 'left_out' as text
                        from tasks t
                        join nodes n on n.id = t.assignee_node_id
                        where t.id = ? and t.routing_decision ->> 'left_out' is not null""")
                .param(taskId)
                .query((rs, row) -> Gap.of(rs.getString("title"), Gap.Reason.NOT_COVERED, rs.getString("text")))
                .optional().ifPresent(gaps::add);
        return gaps;
    }

    /** What an earlier attempt already stored: the answer that went up, or the hold it is waiting in. */
    private Optional<AggregateResult> aggregated(JdbcClient tx, Task task, TaskInput input) {
        Optional<TaskOutcome> submitted = submittedOutcome(tx, task.id());
        if (submitted.isPresent()) {
            return submitted.map(AggregateResult::wentUp);
        }
        return tx.sql("""
                        select h.id, h.on_timeout,
                               (select r.id from hitl_requests r where r.task_id = h.task_id and r.kind = 'review'
                                order by r.created_at limit 1) as request_id
                        from holds h where h.task_id = ?""")
                .param(task.id())
                .query((rs, row) -> AggregateResult.held(rs.getObject("id", UUID.class),
                        rs.getObject("request_id", UUID.class), humanSla(tx, task.assigneeNode(), input),
                        rs.getString("on_timeout").toUpperCase(Locale.ROOT)))
                .optional();
    }

    /**
     * Stores the aggregated answer as a draft nobody above can read, the hold, and a review request for the node's
     * holder; the task waits in {@code awaiting_approval} (ADR-0022 §8). The hold is inserted {@code held} and moves
     * to {@code awaiting_review} with its request, as {@code HoldMachine} does on {@code Started}.
     */
    private AggregateResult hold(JdbcClient tx, TenantId tenant, Task task, TaskInput input, Aggregation aggregation,
            Hold hold, UUID reviewer) {
        AggregatedAnswer aggregated = aggregation.answer();
        UUID draftId = insertResponse(tx, tenant, task, aggregated.kind(), aggregated.text(), "system", null,
                null, aggregation.model().orElse(null), true, gapsJson(aggregated.gaps()));
        aggregation.usage().ifPresent(usage -> recordCost(tx, draftId, usage));
        List<UUID> claimIds = insertClaims(tx, tenant, task.graphId(), draftId, aggregated.claims());

        UUID holdId = Uuid7.generate();
        String conflicts = aggregated.conflicts().stream()
                .map(conflict -> "{\"claim_id\":\"%s\",\"confidence\":%s}".formatted(
                        claimIds.get(conflict.claimIndex()), Double.toString(conflict.confidence())))
                .collect(Collectors.joining(",", "[", "]"));
        tx.sql("""
                        insert into holds (id, tenant_id, task_id, draft_response_id, triggered, held_claim_ids,
                                           conflicts, on_timeout, window_ends_at)
                        values (?, ?, ?, ?, ?::text[], ?::uuid[], ?::jsonb, ?, ?)
                        """)
                .params(holdId, tenant.value(), task.id(), draftId,
                        hold.triggered().stream().map(c -> c.name().toLowerCase(Locale.ROOT)).sorted()
                                .collect(Collectors.joining(",", "{", "}")),
                        uuidArray(hold.heldClaims().stream().sorted().map(claimIds::get).toList()), conflicts,
                        hold.onTimeout().name().toLowerCase(Locale.ROOT),
                        timestamp(Instant.ofEpochMilli(input.deadlineEpochMillis())))
                .update();
        long sla = humanSla(tx, task.assigneeNode(), input);
        UUID requestId = insertHumanRequest(tx, tenant, task.id(), reviewer, sla, "review", draftId);
        tx.sql("update holds set state = 'awaiting_review' where id = ?").param(holdId).update();
        setState(tx, task.id(), "awaiting_approval");
        audit(tx, tenant, "system", null, task.assigneeNode(), "response.held", "hold", holdId, Map.of(
                "triggered", String.join(",", hold.triggered().stream().map(Enum::name).sorted().toList()),
                "heldClaims", Integer.toString(hold.heldClaims().size()),
                "onTimeout", hold.onTimeout().name()));
        return AggregateResult.held(holdId, requestId, sla, hold.onTimeout().name());
    }

    // ------------------------------------------------------------------ holds (ADR-0022)

    @Override
    public TaskOutcome decideHold(TaskInput input, ReviewDecision decision) {
        TenantId tenant = new TenantId(input.tenantId());
        Optional<HoldDecision> parsed = decision.toHoldDecision();
        if (parsed.isEmpty()) {
            return null;
        }
        // What the decider may see (AC10). SpiceDB is asked outside the transaction; what a hold holds never changes,
        // so the answer still fits the hold read again under the lock below.
        Map<UUID, Set<UUID>> heldSources = transactions.inTenant(tenant, tx -> tx.sql("""
                                select draft_response_id, held_claim_ids from holds where task_id = ?""")
                        .param(input.taskId())
                        .query((rs, row) -> {
                            Set<UUID> heldIds = Set.of((UUID[]) rs.getArray("held_claim_ids").getArray());
                            Map<UUID, Set<UUID>> sources = new LinkedHashMap<>(
                                    ReviewVisibility.sources(tx, rs.getObject("draft_response_id", UUID.class)));
                            sources.keySet().retainAll(heldIds);
                            return sources;
                        })
                        .optional())
                .orElse(Map.of());
        Set<UUID> unseen = visibility.unseen(heldSources, decision.userId());
        List<RequestClosed> closed = new ArrayList<>();
        return afterCommit(closed, transactions.inTenant(tenant, tx -> {
            Task task = lockTask(tx, input.taskId());
            Optional<OpenHold> hold = openHold(tx, task.id());
            boolean validRequest = tx.sql("""
                            select count(*) from hitl_requests
                            where id = ? and task_id = ? and recipient_user_id = ? and kind = 'review'
                              and status in ('pending', 'escalated')
                            """)
                    .params(decision.requestId(), task.id(), decision.userId())
                    .query(Long.class).single() == 1;
            if (hold.isEmpty() || !validRequest) {
                return null;   // the hold ended, or this person may not decide it (AC9)
            }
            // Tool data is decided claim by claim, and only that way; other holds never claim by claim (ADR-0025 §4).
            if (hold.get().toolData() != (parsed.get() instanceof HoldDecision.PerClaim)) {
                return null;
            }
            UUID finalId;
            String kind;
            switch (parsed.get()) {
                case HoldDecision.Approve approve when !unseen.isEmpty() -> {
                    // Some held claims the reviewer couldn't see: they go up too, marked as not reviewed.
                    HeldDraft draft = heldDraft(tx, task, hold.get());
                    FinalAnswer answer = FinalAnswer.approve(draft, indexes(tx, hold.get(), unseen));
                    finalId = supersede(tx, tenant, task, hold.get().draftId(), answer, approve.reviewer());
                    kind = answer.kind();
                }
                case HoldDecision.Approve approve -> {
                    tx.sql("""
                                    update responses set status = 'submitted', submitted_at = now(), approved_by_user_id = ?
                                    where id = ?""")
                            .params(approve.reviewer(), hold.get().draftId()).update();
                    finalId = hold.get().draftId();
                    kind = tx.sql("select kind from responses where id = ?").param(finalId).query(String.class).single();
                }
                case HoldDecision.PerClaim perClaim -> {
                    Optional<TaskOutcome> decided = decideToolClaims(tx, tenant, task, hold.get(), perClaim);
                    if (decided.isEmpty()) {
                        return null;
                    }
                    finalId = decided.get().responseId();
                    kind = decided.get().kind();
                }
                case HoldDecision.Rewrite rewrite -> {
                    if (unseen.containsAll(hold.get().heldClaimIds())) {
                        return null;   // nothing they may see to rewrite; HumanTaskService refuses this up front
                    }
                    HeldDraft draft = heldDraft(tx, task, hold.get());
                    FinalAnswer answer = FinalAnswer.rewrite(draft, rewrite.text(), rewrite.reviewer(),
                            indexes(tx, hold.get(), unseen));
                    finalId = supersede(tx, tenant, task, hold.get().draftId(), answer, rewrite.reviewer());
                    kind = answer.kind();
                }
            }
            tx.sql("""
                            update holds set state = 'resolved', decision = ?, decided_by = ?, final_response_id = ?,
                                             closed_at = now()
                            where id = ?""")
                    .params(decision.decision(), decision.userId(), finalId, hold.get().id()).update();
            tx.sql("update hitl_requests set status = 'completed', completed_at = now() where id = ?")
                    .param(decision.requestId()).update();
            closing(tx.sql("update hitl_requests set status = 'cancelled' where task_id = ? and status in ('pending', 'escalated') returning id")
                    .param(task.id()).query(UUID.class).list(), tenant, RequestClosed.Reason.CANCELLED, closed);
            setState(tx, task.id(), kind.equals("declined") ? "declined" : "submitted");
            Map<String, String> details = new LinkedHashMap<>();
            details.put("decision", decision.decision());
            details.put("response", finalId.toString());
            if (parsed.get() instanceof HoldDecision.PerClaim) {
                // How many went up, rewritten or not, and how many stayed behind; never the statements themselves.
                Map<String, Long> counts = new HashMap<>();
                tx.sql("select action, count(*) as n from hold_claim_decisions where hold_id = ? group by action")
                        .param(hold.get().id())
                        .query((rs, n) -> counts.put(rs.getString("action"), rs.getLong("n")))
                        .list();
                details.put("approved", counts.getOrDefault("approve", 0L).toString());
                details.put("rewritten", counts.getOrDefault("rewrite", 0L).toString());
                details.put("withheld", counts.getOrDefault("withhold", 0L).toString());
            }
            audit(tx, tenant, "user", decision.userId(), task.assigneeNode(), "hold.resolved", "hold", hold.get().id(),
                    details);
            return new TaskOutcome(task.id(), kind, finalId);
        }));
    }

    @Override
    public TaskOutcome releaseHold(TaskInput input) {
        TenantId tenant = new TenantId(input.tenantId());
        List<RequestClosed> closed = new ArrayList<>();
        return afterCommit(closed, transactions.inTenant(tenant, tx -> {
            Task task = lockTask(tx, input.taskId());
            Optional<OpenHold> hold = openHold(tx, task.id());
            if (hold.isEmpty()) {
                // A retry, or a decision that got there first: what went up stays.
                return submittedOutcome(tx, task.id()).orElseThrow(
                        () -> new IllegalStateException("task " + task.id() + " has no open hold and no answer"));
            }
            // Tool data nobody reviewed never goes up (ADR-0025 §4): every held claim is withheld.
            FinalAnswer answer = hold.get().toolData()
                    ? FinalAnswer.unreviewed(heldDraft(tx, task, hold.get()), draftClaimIds(tx, hold.get()),
                            FinalAnswer.Unreviewed.DEADLINE)
                    : FinalAnswer.release(heldDraft(tx, task, hold.get()), hold.get().onTimeout());
            UUID finalId = supersede(tx, tenant, task, hold.get().draftId(), answer, null);
            tx.sql("update holds set state = 'released', final_response_id = ?, closed_at = now() where id = ?")
                    .params(finalId, hold.get().id()).update();
            closing(tx.sql("update hitl_requests set status = 'expired' where task_id = ? and status in ('pending', 'escalated') returning id")
                    .param(task.id()).query(UUID.class).list(), tenant, RequestClosed.Reason.EXPIRED, closed);
            setState(tx, task.id(), answer.kind().equals("declined") ? "declined" : "submitted");
            audit(tx, tenant, "system", null, task.assigneeNode(), "hold.released", "hold", hold.get().id(),
                    Map.of("onTimeout", hold.get().onTimeout().name(), "response", finalId.toString()));
            return new TaskOutcome(task.id(), answer.kind(), finalId);
        }));
    }

    /** @param toolData whether it holds tool-based claims (ADR-0025 §4): decided claim by claim, withheld at the end */
    private record OpenHold(UUID id, UUID draftId, List<UUID> heldClaimIds, TimeoutAction onTimeout, boolean toolData) {}

    private static Optional<OpenHold> openHold(JdbcClient tx, UUID taskId) {
        return tx.sql("""
                        select id, draft_response_id, held_claim_ids, on_timeout, 'tool_data' = any (triggered) as tool_data
                        from holds
                        where task_id = ? and state in ('held', 'awaiting_review', 'escalated')
                        for update""")
                .param(taskId)
                .query((rs, row) -> new OpenHold(rs.getObject("id", UUID.class),
                        rs.getObject("draft_response_id", UUID.class),
                        List.of((UUID[]) rs.getArray("held_claim_ids").getArray()),
                        TimeoutAction.valueOf(rs.getString("on_timeout").toUpperCase(Locale.ROOT)),
                        rs.getBoolean("tool_data")))
                .optional();
    }

    /**
     * Records the holder's decision on each held tool-based claim and stores what goes up (ADR-0025 §4). Empty, and
     * nothing stored, unless the decider is the holder whose token made every call and still holds the node, and
     * every decided claim is held. A held claim without an action is recorded as withheld.
     */
    private Optional<TaskOutcome> decideToolClaims(JdbcClient tx, TenantId tenant, Task task, OpenHold hold,
            HoldDecision.PerClaim decision) {
        if (!mayApproveToolData(tx, task, decision.reviewer())
                || !hold.heldClaimIds().containsAll(decision.choices().keySet())) {
            return Optional.empty();
        }
        List<UUID> claimIds = draftClaimIds(tx, hold);
        Map<Integer, ClaimChoice> byIndex = new HashMap<>();
        for (UUID held : hold.heldClaimIds()) {
            ClaimChoice choice = decision.choices().getOrDefault(held, ClaimChoice.withhold());
            byIndex.put(claimIds.indexOf(held), choice);
            tx.sql("insert into hold_claim_decisions (tenant_id, hold_id, claim_id, action, text) values (?, ?, ?, ?, ?)")
                    .params(tenant.value(), hold.id(), held, choice.action().dbValue(), choice.text())
                    .update();
        }
        FinalAnswer answer = FinalAnswer.perClaim(heldDraft(tx, task, hold), claimIds, byIndex, decision.reviewer());
        UUID finalId = supersede(tx, tenant, task, hold.draftId(), answer, decision.reviewer());
        return Optional.of(new TaskOutcome(task.id(), answer.kind(), finalId));
    }

    /** The held draft's claim ids, in the order {@link #heldDraft} lists its claims. */
    private static List<UUID> draftClaimIds(JdbcClient tx, OpenHold hold) {
        return tx.sql("select id from claims where response_id = ? order by ordinal")
                .param(hold.draftId()).query(UUID.class).list();
    }

    /** Indexes into the draft's claims (by ordinal, as {@link #heldDraft} lists them) of the claims in {@code claimIds}. */
    private static Set<Integer> indexes(JdbcClient tx, OpenHold hold, Set<UUID> claimIds) {
        List<UUID> ids = tx.sql("select id from claims where response_id = ? order by ordinal")
                .param(hold.draftId()).query(UUID.class).list();
        return IntStream.range(0, ids.size()).filter(i -> claimIds.contains(ids.get(i))).boxed()
                .collect(Collectors.toSet());
    }

    /** The draft as {@link FinalAnswer} needs it: its claims with sources and derivation, and the gaps today. */
    private HeldDraft heldDraft(JdbcClient tx, Task task, OpenHold hold) {
        Map.Entry<String, String> draft = tx.sql("select kind, answer from responses where id = ?")
                .param(hold.draftId())
                .query((rs, row) -> Map.entry(rs.getString("kind"), rs.getString("answer")))
                .single();
        Map<Integer, List<Map<String, String>>> sources = new HashMap<>();
        tx.sql("""
                        select c.ordinal, e.ord, kv.key, kv.value
                        from claims c
                        cross join lateral jsonb_array_elements(c.sources) with ordinality e(elem, ord)
                        cross join lateral jsonb_each_text(e.elem) kv
                        where c.response_id = ?
                        order by c.ordinal, e.ord""")
                .param(hold.draftId())
                .query((rs, row) -> {
                    List<Map<String, String>> list = sources.computeIfAbsent(rs.getInt("ordinal"), k -> new ArrayList<>());
                    int ord = rs.getInt("ord");
                    while (list.size() < ord) {
                        list.add(new LinkedHashMap<>());
                    }
                    list.get(ord - 1).put(rs.getString("key"), rs.getString("value"));
                    return 0;
                })
                .list();
        List<UUID> ids = new ArrayList<>();
        List<ClaimDraft> claims = tx.sql("""
                        select id, ordinal, text, label, categories, derived_from_claim_ids, answers_question from claims
                        where response_id = ? order by ordinal""")
                .param(hold.draftId())
                .query((rs, row) -> {
                    ids.add(rs.getObject("id", UUID.class));
                    return new ClaimDraft(rs.getString("text"), SensitivityLabel.fromDbValue(rs.getString("label")),
                            textArray(rs.getArray("categories")),
                            sources.getOrDefault(rs.getInt("ordinal"), List.of()).stream().map(Map::copyOf).toList(),
                            List.of((UUID[]) rs.getArray("derived_from_claim_ids").getArray()),
                            rs.getBoolean("answers_question"));
                })
                .list();
        Set<Integer> held = new HashSet<>();
        for (int i = 0; i < ids.size(); i++) {
            if (hold.heldClaimIds().contains(ids.get(i))) {
                held.add(i);
            }
        }
        String nodeTitle = graph.node(tx, task.assigneeNode()).map(GraphNode::title).orElseThrow();
        return new HeldDraft(draft.getKey(), draft.getValue(), claims, held, nodeTitle,
                GapQueries.of(tx, hold.draftId()));
    }


    /** Stores what goes up as the next version of the node's response; the draft becomes superseded. */
    private static UUID supersede(JdbcClient tx, TenantId tenant, Task task, UUID draftId, FinalAnswer answer,
            UUID approvedBy) {
        // Responses keep submitted_at for every status but draft (V4): for a superseded draft it is when it left draft.
        tx.sql("update responses set status = 'superseded', submitted_at = now() where id = ?")
                .param(draftId).update();
        UUID id = insertResponse(tx, tenant, task, answer.kind(), answer.text(), "system", approvedBy, null, null,
                false, gapsJson(answer.gaps()));
        insertClaims(tx, tenant, task.graphId(), id, answer.claims());
        return id;
    }

    /**
     * Per claim, the nodes whose own answers it comes from (#27): follows {@code derived_from_claim_ids} down to claims
     * that derive from nothing, and takes the node of the task each was answered in. {@code union} drops repeats, so a
     * claim cited twice is walked once.
     */
    private static Map<UUID, Set<UUID>> claimOrigins(JdbcClient tx, List<UUID> claimIds) {
        if (claimIds.isEmpty()) {
            return Map.of();
        }
        return tx.sql("""
                        with recursive walk (top, id, derived) as (
                            select c.id, c.id, c.derived_from_claim_ids from claims c where c.id = any (?::uuid[])
                            union
                            select w.top, d.id, d.derived_from_claim_ids
                            from walk w join claims d on d.id = any (w.derived)
                        )
                        select w.top, t.assignee_node_id
                        from walk w
                        join claims c on c.id = w.id
                        join responses r on r.id = c.response_id
                        join tasks t on t.id = r.task_id
                        where cardinality(w.derived) = 0""")
                .param(uuidArray(claimIds))
                .query((rs, row) -> Map.entry(rs.getObject("top", UUID.class),
                        rs.getObject("assignee_node_id", UUID.class)))
                .list().stream()
                .collect(Collectors.groupingBy(Map.Entry::getKey,
                        Collectors.mapping(Map.Entry::getValue, Collectors.toSet())));
    }

    private List<ChildResult> childResults(JdbcClient tx, UUID taskId) {
        record Child(UUID taskId, String title, String question, String state, String reason, UUID responseId, String kind,
                String answer) {}
        List<Child> children = tx.sql("""
                        select t.id, n.title, t.question, t.state, t.routing_decision ->> 'reason' as reason,
                               r.id as response_id, r.kind, r.answer
                        from tasks t
                        join nodes n on n.id = t.assignee_node_id
                        left join responses r on r.task_id = t.id and r.status = 'submitted'
                        where t.parent_task_id = ?
                        order by t.created_at, t.id
                        """)
                .param(taskId)
                .query((rs, row) -> new Child(rs.getObject("id", UUID.class), rs.getString("title"),
                        rs.getString("question"), rs.getString("state"), rs.getString("reason"),
                        rs.getObject("response_id", UUID.class), rs.getString("kind"), rs.getString("answer")))
                .list();

        List<UUID> responseIds = children.stream().map(Child::responseId).filter(Objects::nonNull).toList();
        Map<UUID, List<StoredClaim>> claims = responseIds.isEmpty() ? Map.of() : tx.sql("""
                        select response_id, id, text, label, categories, answers_question from claims
                        where response_id = any (?::uuid[]) order by response_id, ordinal
                        """)
                .param(uuidArray(responseIds))
                .query((rs, row) -> Map.entry(rs.getObject("response_id", UUID.class), new StoredClaim(
                        rs.getObject("id", UUID.class), rs.getString("text"),
                        SensitivityLabel.fromDbValue(rs.getString("label")), textArray(rs.getArray("categories")),
                        rs.getBoolean("answers_question"))))
                .list().stream()
                .collect(Collectors.groupingBy(Map.Entry::getKey, LinkedHashMap::new,
                        Collectors.mapping(Map.Entry::getValue, Collectors.toList())));

        // Every gap below a child is in its response's gaps (ADR-0024 §3): this is how they travel up.
        Map<UUID, List<Gap>> gaps = GapQueries.of(tx, responseIds);
        Map<UUID, Set<UUID>> origins = claimOrigins(tx, claims.values().stream().flatMap(List::stream)
                .map(StoredClaim::id).toList());

        return children.stream().map(child -> {
            if (child.responseId() != null) {
                List<StoredClaim> own = claims.getOrDefault(child.responseId(), List.of());
                Map<UUID, Set<UUID>> ownOrigins = new HashMap<>();
                own.forEach(claim -> ownOrigins.put(claim.id(), origins.getOrDefault(claim.id(), Set.of())));
                return new ChildResult(child.title(), child.kind(), Optional.of(child.answer()), own,
                        gaps.getOrDefault(child.responseId(), List.of()), ownOrigins, child.question());
            }
            String outcome = switch (child.state()) {
                case "declined" -> "declined";
                case "cancelled" -> "failed";
                default -> "timed_out";
            };
            return new ChildResult(child.title(), outcome, Optional.ofNullable(child.reason()), List.of())
                    .asked(child.question());
        }).toList();
    }

    @Override
    public void closeCase(UUID tenantId, UUID caseId, TaskOutcome rootOutcome) {
        String status = switch (rootOutcome.kind()) {
            case "answer" -> "answered";
            case "partial" -> "partially_answered";
            // The org couldn't answer: the node declined, everything was withheld, or time ran out (#16).
            case "declined", "timed_out" -> "unanswered";
            default -> "failed";
        };
        transactions.runInTenant(new TenantId(tenantId), tx -> {
            int updated = tx.sql("""
                            update cases set status = ?, final_response_id = ?, closed_at = now()
                            where id = ? and status = 'open'
                            """)
                    .params(status, rootOutcome.responseId(), caseId).update();
            if (updated == 1) {
                audit(tx, new TenantId(tenantId), "system", null, null, "case.closed", "case", caseId,
                        Map.of("status", status));
            }
        });
    }

    @Override
    public void notifyAsker(UUID tenantId, UUID caseId) {
        TenantId tenant = new TenantId(tenantId);
        Optional<CaseResultNotice> notice = transactions.inTenant(tenant, tx -> {
            Map<String, String> channelRef = new HashMap<>();
            tx.sql("select key, value from cases, jsonb_each_text(channel_ref) where id = ?")
                    .param(caseId)
                    .query((rs, row) -> channelRef.put(rs.getString("key"), rs.getString("value")))
                    .list();
            if (channelRef.isEmpty()) {
                return Optional.<CaseResultNotice>empty();   // asked through the API: read through the API
            }
            return tx.sql("""
                            select c.asker_user_id, c.status, r.answer, r.id as response_id
                            from cases c left join responses r on r.id = c.final_response_id
                            where c.id = ? and c.status <> 'open'
                            """)
                    .param(caseId)
                    .query((rs, row) -> {
                        UUID responseId = rs.getObject("response_id", UUID.class);
                        return new CaseResultNotice(tenantId, caseId, rs.getObject("asker_user_id", UUID.class),
                                rs.getString("status"), Optional.ofNullable(rs.getString("answer")), channelRef,
                                responseId == null ? List.of() : GapQueries.of(tx, responseId));
                    })
                    .optional();
        });
        notice.ifPresent(results::notify);   // outside the transaction: chat calls never hold a connection
    }

    @Override
    public void failCase(UUID tenantId, UUID caseId, String reason) {
        transactions.runInTenant(new TenantId(tenantId), tx -> {
            int updated = tx.sql("update cases set status = 'failed', closed_at = now() where id = ? and status = 'open'")
                    .param(caseId).update();
            if (updated == 1) {
                audit(tx, new TenantId(tenantId), "system", null, null, "case.failed", "case", caseId,
                        Map.of("reason", String.valueOf(reason)));
            }
        });
    }

    // ------------------------------------------------------------------ helpers

    /** @param originalQuestion the question of the case, as the asker wrote it */
    private record Task(UUID id, UUID caseId, UUID graphId, UUID assigneeNode, String question, String originalQuestion,
            UUID asker, String routingAction, String routingReason, long slaMillis) {

        boolean routed() {
            return routingAction != null;
        }
    }

    private record RoutingInput(Task task, RoutingContext context, Optional<ProviderConfig> routerProvider) {}

    private static final String TASK_QUERY = """
            select t.id, t.case_id, t.graph_id, t.assignee_node_id, t.question, c.question as original_question,
                   c.asker_user_id,
                   t.routing_decision ->> 'action' as action, t.routing_decision ->> 'reason' as reason,
                   coalesce((t.routing_decision ->> 'sla_ms')::bigint, 0) as sla_ms
            from tasks t join cases c on c.id = t.case_id
            where t.id = ?
            """;

    private static Task task(JdbcClient tx, UUID taskId) {
        return tx.sql(TASK_QUERY).param(taskId).query(CaseActivitiesImpl::mapTask).optional()
                .orElseThrow(() -> new IllegalStateException("task not found: " + taskId));
    }

    private static Task lockTask(JdbcClient tx, UUID taskId) {
        return tx.sql(TASK_QUERY + " for update of t").param(taskId).query(CaseActivitiesImpl::mapTask).optional()
                .orElseThrow(() -> new IllegalStateException("task not found: " + taskId));
    }

    private static Task mapTask(ResultSet rs, int row) throws SQLException {
        return new Task(rs.getObject("id", UUID.class), rs.getObject("case_id", UUID.class),
                rs.getObject("graph_id", UUID.class), rs.getObject("assignee_node_id", UUID.class),
                rs.getString("question"), rs.getString("original_question"), rs.getObject("asker_user_id", UUID.class),
                rs.getString("action"), rs.getString("reason"), rs.getLong("sla_ms"));
    }

    private static Optional<TaskOutcome> submittedOutcome(JdbcClient tx, UUID taskId) {
        return tx.sql("select id, kind from responses where task_id = ? and status = 'submitted'")
                .param(taskId)
                .query((rs, row) -> new TaskOutcome(taskId, rs.getString("kind"), rs.getObject("id", UUID.class)))
                .optional();
    }

    private static void setState(JdbcClient tx, UUID taskId, String state) {
        tx.sql("update tasks set state = ?, updated_at = now() where id = ? and state not in " + TERMINAL_STATES)
                .params(state, taskId).update();
    }

    private static UUID insertResponse(JdbcClient tx, TenantId tenant, Task task, String kind, String answer,
            String producedBy, UUID approvedBy, BigDecimal confidence, String model) {
        return insertResponse(tx, tenant, task, kind, answer, producedBy, approvedBy, confidence, model, false);
    }

    /** @param draft true for a held answer (ADR-0022): stored, but nobody above reads it until the hold ends */
    private static UUID insertResponse(JdbcClient tx, TenantId tenant, Task task, String kind, String answer,
            String producedBy, UUID approvedBy, BigDecimal confidence, String model, boolean draft) {
        return insertResponse(tx, tenant, task, kind, answer, producedBy, approvedBy, confidence, model, draft, "[]");
    }

    /** @param gaps what the answer doesn't cover, as {@code responses.gaps} JSON (ADR-0024; see {@link #gapsJson}) */
    private static UUID insertResponse(JdbcClient tx, TenantId tenant, Task task, String kind, String answer,
            String producedBy, UUID approvedBy, BigDecimal confidence, String model, boolean draft, String gaps) {
        UUID id = Uuid7.generate();
        tx.sql("""
                        insert into responses (id, tenant_id, graph_id, task_id, author_node_id, version, status, kind,
                                               answer, confidence, produced_by, approved_by_user_id, model, submitted_at,
                                               gaps)
                        values (?, ?, ?, ?, ?, (select coalesce(max(version), 0) + 1 from responses where task_id = ?),
                                ?, ?, ?, ?, ?, ?, ?, case when ? then null else now() end, ?::jsonb)
                        """)
                .params(id, tenant.value(), task.graphId(), task.id(), task.assigneeNode(), task.id(),
                        draft ? "draft" : "submitted", kind, answer, confidence, producedBy, approvedBy, model, draft,
                        gaps)
                .update();
        return id;
    }

    /** Gaps as stored in {@code responses.gaps}: {@code [{"node", "reason", "text"}]}. */
    static String gapsJson(List<Gap> gaps) {
        return Json.objects(gaps.stream()
                .map(gap -> Map.of("node", gap.node(), "reason", gap.reason().dbValue(), "text", gap.text()))
                .toList());
    }

    /** Token usage of a model-produced response, for cost attribution (FR-B6 cost, open question Q14). */
    private static void recordCost(JdbcClient tx, UUID responseId, TokenUsage usage) {
        if (usage.equals(TokenUsage.NONE)) {
            return;
        }
        tx.sql("""
                        update responses set cost = jsonb_build_object('input_tokens', ?::bigint,
                                'output_tokens', ?::bigint, 'reasoning_tokens', ?::bigint)
                        where id = ?
                        """)
                .params(usage.inputTokens(), usage.outputTokens(), usage.reasoningTokens(), responseId)
                .update();
    }

    /** Returns the new claims' ids, in order. */
    private static List<UUID> insertClaims(JdbcClient tx, TenantId tenant, UUID graphId, UUID responseId,
            List<ClaimDraft> claims) {
        List<UUID> ids = new ArrayList<>();
        for (int ordinal = 0; ordinal < claims.size(); ordinal++) {
            ClaimDraft claim = claims.get(ordinal);
            UUID id = Uuid7.generate();
            ids.add(id);
            tx.sql("""
                            insert into claims (id, tenant_id, graph_id, response_id, ordinal, text, label, categories,
                                                sources, derived_from_claim_ids, answers_question)
                            values (?, ?, ?, ?, ?, ?, ?, ?::text[], ?::jsonb, ?::uuid[], ?)
                            """)
                    .params(id, tenant.value(), graphId, responseId, ordinal, claim.text(),
                            claim.label().dbValue(), "{" + String.join(",", claim.categories()) + "}",
                            Json.objects(claim.sources()), uuidArray(claim.derivedFrom()), claim.answersQuestion())
                    .update();
        }
        return ids;
    }

    private static void audit(JdbcClient tx, TenantId tenant, String actorKind, UUID actorUser, UUID actorNode,
            String action, String objectType, UUID objectId, Map<String, String> details) {
        tx.sql("""
                        insert into audit_events (tenant_id, actor_kind, actor_user_id, actor_node_id, action,
                                                  object_type, object_id, details)
                        values (?, ?, ?, ?, ?, ?, ?, ?::jsonb)
                        """)
                .params(tenant.value(), actorKind, actorUser, actorNode, action, objectType, objectId, Json.object(details))
                .update();
    }

    private static String uuidArray(List<UUID> ids) {
        return ids.stream().map(UUID::toString).collect(Collectors.joining(",", "{", "}"));
    }

    private static List<String> textArray(Array array) throws SQLException {
        return array == null ? List.of() : Arrays.asList((String[]) array.getArray());
    }

    private static OffsetDateTime timestamp(Instant instant) {
        return instant.atOffset(ZoneOffset.UTC);
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        return rs.getObject(column, OffsetDateTime.class).toInstant();
    }
}
