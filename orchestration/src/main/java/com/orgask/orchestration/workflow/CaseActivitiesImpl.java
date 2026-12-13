package com.orgask.orchestration.workflow;

import com.orgask.authz.Authorizer;
import com.orgask.authz.Consistency;
import com.orgask.authz.ObjectRef;
import com.orgask.authz.SubjectRef;
import com.orgask.core.SensitivityLabel;
import com.orgask.core.TenantId;
import com.orgask.core.Uuid7;
import com.orgask.graph.GraphNode;
import com.orgask.graph.NodeBinding;
import com.orgask.graph.OrgGraphQueries;
import com.orgask.llm.TokenUsage;
import com.orgask.orchestration.ClaimDraft;
import com.orgask.orchestration.Json;
import com.orgask.orchestration.StoredClaim;
import com.orgask.orchestration.agents.AgentAnswer;
import com.orgask.orchestration.agents.AgentAnswerer;
import com.orgask.orchestration.agents.AgentRequest;
import com.orgask.orchestration.aggregation.AggregatedAnswer;
import com.orgask.orchestration.aggregation.Aggregation;
import com.orgask.orchestration.aggregation.ChildResult;
import com.orgask.orchestration.hold.HoldPolicy;
import com.orgask.orchestration.notify.HumanTaskNotice;
import com.orgask.orchestration.notify.CaseResultNotice;
import com.orgask.orchestration.notify.CaseResultNotifier;
import com.orgask.orchestration.notify.HumanTaskNotifier;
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
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.jdbc.core.simple.JdbcClient;

/** Database, SpiceDB and notification work of the case workflows. See {@link CaseActivities}. */
public final class CaseActivitiesImpl implements CaseActivities {

    private static final String TERMINAL_STATES = "('submitted', 'declined', 'timed_out', 'cancelled')";

    private final TenantTransactions transactions;
    private final Authorizer authorizer;
    private final Routers routers;
    private final Aggregators aggregators;
    private final CaseResultNotifier results;
    private final AgentAnswerer agents;
    private final HumanTaskNotifier notifier;
    private final OrgGraphQueries graph = new OrgGraphQueries();
    private final LlmProviderQueries providers = new LlmProviderQueries();
    private final HoldPolicyQueries holdPolicies = new HoldPolicyQueries();

    public CaseActivitiesImpl(TenantTransactions transactions, Authorizer authorizer, Routers routers,
            Aggregators aggregators, AgentAnswerer agents, HumanTaskNotifier notifier, CaseResultNotifier results) {
        this.transactions = Objects.requireNonNull(transactions);
        this.authorizer = Objects.requireNonNull(authorizer);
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
                decision = new RoutingDecision.Delegate(accepted, delegate.reason() + "; %d refused by authorization"
                        .formatted(delegate.targets().size() - accepted.size()));
            }
        }

        // 3. Store, unless a retry of this activity got there first.
        Routed chosen = new Routed(decision, routed.router(), routed.model(), routed.usage());
        return transactions.inTenant(tenant, tx -> {
            Task task = lockTask(tx, input.taskId());
            if (task.routed()) {
                return storedRoute(tx, task);
            }
            return storeRoute(tx, tenant, task, input, chosen);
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
        return new RoutingContext(task.question(), node, graph.binding(tx, node.id()), graph.currentHolder(tx, node.id()),
                candidates, input.depth(), input.limits().maxDepth(), input.limits().maxFanOut(), task.asker(), charters);
    }

    private static RoutingDecision withReason(RoutingDecision decision, String reason) {
        return switch (decision) {
            case RoutingDecision.Delegate d -> new RoutingDecision.Delegate(d.targets(), reason);
            case RoutingDecision.AskHuman h -> new RoutingDecision.AskHuman(h.userId(), reason);
            case RoutingDecision.AnswerWithAgent a -> new RoutingDecision.AnswerWithAgent(reason);
            case RoutingDecision.Decline d -> new RoutingDecision.Decline(reason);
        };
    }

    private RouteResult storeRoute(JdbcClient tx, TenantId tenant, Task task, TaskInput input, Routed routed) {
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
            }
            case RoutingDecision.AskHuman ask -> {
                action = RouteResult.ASK_HUMAN;
                state = "awaiting_human";
                NodeBinding binding = graph.binding(tx, task.assigneeNode());
                sla = binding.sla().map(Duration::toMillis).orElse(input.limits().humanSlaMillis());
                requestId = insertHumanRequest(tx, tenant, task.id(), ask.userId(), sla);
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
                        set routing_decision = jsonb_build_object('router', ?::text, 'model', ?::text, 'action', ?::text,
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
        boolean canHold = HoldPolicy.nodeCanHold(graph.binding(tx, task.assigneeNode()).kind(),
                graph.currentHolder(tx, task.assigneeNode()).isPresent(), input.depth() == 0);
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

    private static UUID insertHumanRequest(JdbcClient tx, TenantId tenant, UUID taskId, UUID recipient, long slaMillis) {
        UUID id = Uuid7.generate();
        tx.sql("""
                        insert into hitl_requests (id, tenant_id, task_id, recipient_user_id, kind, channel, due_at)
                        values (?, ?, ?, ?, 'answer', 'web', now() + make_interval(secs => ?::double precision / 1000))
                        """)
                .params(id, tenant.value(), taskId, recipient, slaMillis)
                .update();
        return id;
    }

    // ------------------------------------------------------------------ humans

    @Override
    public void notifyHuman(UUID tenantId, UUID requestId, boolean reminder) {
        HumanTaskNotice notice = transactions.inTenant(new TenantId(tenantId), tx -> tx.sql("""
                        select h.recipient_user_id, h.due_at, t.case_id, t.question, n.title
                        from hitl_requests h
                        join tasks t on t.id = h.task_id
                        join nodes n on n.id = t.assignee_node_id
                        where h.id = ?
                        """)
                .param(requestId)
                .query((rs, row) -> new HumanTaskNotice(tenantId, requestId, rs.getObject("recipient_user_id", UUID.class),
                        rs.getObject("case_id", UUID.class), rs.getString("title"), rs.getString("question"),
                        instant(rs, "due_at"), reminder))
                .single());
        notifier.notify(notice);
    }

    @Override
    public TaskOutcome recordHumanAnswer(TaskInput input, HumanAnswer answer) {
        TenantId tenant = new TenantId(input.tenantId());
        return transactions.inTenant(tenant, tx -> {
            Task task = lockTask(tx, input.taskId());
            Optional<TaskOutcome> existing = submittedOutcome(tx, task.id());
            if (existing.isPresent()) {
                return existing.get();
            }
            boolean valid = tx.sql("""
                            select count(*) from hitl_requests
                            where id = ? and task_id = ? and recipient_user_id = ? and status in ('pending', 'escalated')
                            """)
                    .params(answer.requestId(), task.id(), answer.userId())
                    .query(Long.class).single() == 1;
            if (!valid || answer.text() == null || answer.text().isBlank()) {
                return null;
            }
            String kind = answer.declined() ? "declined" : "answer";
            UUID responseId = insertResponse(tx, tenant, task, kind, answer.text().strip(), "human", answer.userId(),
                    null, null);
            if (!answer.declined()) {
                insertClaims(tx, tenant, task.graphId(), responseId, List.of(new ClaimDraft(answer.text().strip(),
                        SensitivityLabel.INTERNAL, List.of(),
                        List.of(Map.of("type", "human", "userId", answer.userId().toString())), List.of())));
            }
            tx.sql("update hitl_requests set status = 'completed', completed_at = now() where id = ?")
                    .param(answer.requestId()).update();
            tx.sql("update hitl_requests set status = 'cancelled' where task_id = ? and status in ('pending', 'escalated')")
                    .param(task.id()).update();
            setState(tx, task.id(), answer.declined() ? "declined" : "submitted");
            audit(tx, tenant, "user", answer.userId(), task.assigneeNode(), "response.submitted", "response", responseId,
                    Map.of("kind", kind, "producedBy", "human"));
            return new TaskOutcome(task.id(), kind, responseId);
        });
    }

    @Override
    public Escalation escalate(TaskInput input, int attempt) {
        TenantId tenant = new TenantId(input.tenantId());
        return transactions.inTenant(tenant, tx -> {
            Task task = lockTask(tx, input.taskId());
            Optional<Map.Entry<UUID, UUID>> open = tx.sql("""
                            select id, recipient_user_id from hitl_requests
                            where task_id = ? and status = 'pending' order by created_at desc limit 1
                            """)
                    .param(task.id())
                    .query((rs, row) -> Map.entry(rs.getObject("id", UUID.class), rs.getObject("recipient_user_id", UUID.class)))
                    .optional();
            long sla = task.slaMillis();
            if (attempt == 0 && open.isPresent()) {
                tx.sql("update hitl_requests set due_at = now() + make_interval(secs => ?::double precision / 1000) where id = ?")
                        .params(sla, open.get().getKey()).update();
                audit(tx, tenant, "system", null, task.assigneeNode(), "task.reminded", "task", task.id(), Map.of());
                return new Escalation(open.get().getKey(), true, sla);
            }
            if (attempt <= 1) {
                Optional<UUID> parentHolder = graph.node(tx, task.assigneeNode())
                        .map(GraphNode::parentId)
                        .flatMap(parent -> graph.currentHolder(tx, parent));
                if (parentHolder.isPresent()
                        && open.map(Map.Entry::getValue).filter(parentHolder.get()::equals).isEmpty()) {
                    Optional<UUID> already = tx.sql("select id from hitl_requests where task_id = ? and recipient_user_id = ?")
                            .params(task.id(), parentHolder.get()).query(UUID.class).optional();
                    if (already.isPresent()) {
                        return new Escalation(already.get(), false, sla);
                    }
                    tx.sql("update hitl_requests set status = 'escalated' where task_id = ? and status = 'pending'")
                            .param(task.id()).update();
                    UUID requestId = insertHumanRequest(tx, tenant, task.id(), parentHolder.get(), sla);
                    setState(tx, task.id(), "escalated");
                    audit(tx, tenant, "system", null, task.assigneeNode(), "task.escalated", "task", task.id(),
                            Map.of("to", parentHolder.get().toString()));
                    return new Escalation(requestId, false, sla);
                }
            }
            return Escalation.exhausted();
        });
    }

    // ------------------------------------------------------------------ agents

    @Override
    public TaskOutcome answerWithAgent(TaskInput input) {
        TenantId tenant = new TenantId(input.tenantId());
        record Prepared(Optional<TaskOutcome> done, AgentRequest request) {}
        Prepared prepared = transactions.inTenant(tenant, tx -> {
            Task task = task(tx, input.taskId());
            Optional<TaskOutcome> existing = submittedOutcome(tx, task.id());
            if (existing.isPresent()) {
                return new Prepared(existing, null);
            }
            GraphNode node = graph.node(tx, task.assigneeNode()).orElseThrow();
            NodeBinding binding = graph.binding(tx, node.id());
            Optional<ProviderConfig> provider = binding.llmProviderId().flatMap(id -> providers.provider(tx, id));
            return new Prepared(Optional.empty(), new AgentRequest(input.tenantId(), task.caseId(), task.id(), node.id(),
                    node.title(), graph.charterSummary(tx, node.id()), binding.model(), provider, task.question()));
        });
        if (prepared.done().isPresent()) {
            return prepared.done().get();
        }

        AgentAnswer answer = agents.answer(prepared.request());

        return transactions.inTenant(tenant, tx -> {
            Task task = lockTask(tx, input.taskId());
            Optional<TaskOutcome> existing = submittedOutcome(tx, task.id());
            if (existing.isPresent()) {
                return existing.get();
            }
            String kind = answer.declined() ? "declined" : "answer";
            UUID responseId = insertResponse(tx, tenant, task, kind, answer.text(), "agent", null,
                    answer.confidence().orElse(null), answer.model().orElse(null));
            recordCost(tx, responseId, answer.usage());
            if (!answer.declined()) {
                List<ClaimDraft> claims = answer.claims().isEmpty()
                        ? List.of(new ClaimDraft(answer.text(), SensitivityLabel.INTERNAL, List.of(),
                                List.of(Map.of("type", "agent", "nodeId", task.assigneeNode().toString())), List.of()))
                        : answer.claims();
                insertClaims(tx, tenant, task.graphId(), responseId, claims);
            }
            setState(tx, task.id(), answer.declined() ? "declined" : "submitted");
            audit(tx, tenant, "agent", null, task.assigneeNode(), "response.submitted", "response", responseId,
                    Map.of("kind", kind, "producedBy", "agent"));
            return new TaskOutcome(task.id(), kind, responseId);
        });
    }

    // ------------------------------------------------------------------ endings

    @Override
    public TaskOutcome decline(TaskInput input, String reason) {
        transactions.runInTenant(new TenantId(input.tenantId()), tx -> setState(tx, input.taskId(), "declined"));
        return TaskOutcome.withoutResponse(input.taskId(), "declined");
    }

    @Override
    public TaskOutcome timeOut(TaskInput input) {
        transactions.runInTenant(new TenantId(input.tenantId()), tx -> {
            setState(tx, input.taskId(), "timed_out");
            tx.sql("update hitl_requests set status = 'expired' where task_id = ? and status in ('pending', 'escalated')")
                    .param(input.taskId()).update();
        });
        return TaskOutcome.withoutResponse(input.taskId(), "timed_out");
    }

    @Override
    public void closeUnfinished(UUID tenantId, List<UUID> taskIds, String state) {
        if (!state.equals("timed_out") && !state.equals("cancelled")) {
            throw new IllegalArgumentException("unexpected state " + state);
        }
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
            tx.sql("update hitl_requests set status = 'expired' where task_id = any (?::uuid[]) and status in ('pending', 'escalated')")
                    .param(uuidArray(subtree)).update();
        });
    }

    @Override
    public TaskOutcome aggregate(TaskInput input) {
        TenantId tenant = new TenantId(input.tenantId());
        // 1. Read the children's results, then let go of the transaction: aggregation may call a model.
        record Prepared(Optional<TaskOutcome> done, String question, List<ChildResult> children,
                Optional<ProviderConfig> provider) {}
        Prepared prepared = transactions.inTenant(tenant, tx -> {
            Task task = lockTask(tx, input.taskId());
            Optional<TaskOutcome> existing = submittedOutcome(tx, task.id());
            if (existing.isPresent()) {
                return new Prepared(existing, null, List.of(), Optional.empty());
            }
            setState(tx, task.id(), "aggregating");
            return new Prepared(Optional.empty(), task.question(), childResults(tx, task.id()),
                    providers.routerProvider(tx));
        });
        if (prepared.done().isPresent()) {
            return prepared.done().get();
        }

        // 2. Aggregate, with no transaction open (ADR-0021).
        Aggregation aggregation = aggregators.aggregate(prepared.provider(), prepared.question(), prepared.children());
        AggregatedAnswer aggregated = aggregation.answer();

        // 3. Store, unless a retry of this activity got there first.
        return transactions.inTenant(tenant, tx -> {
            Task task = lockTask(tx, input.taskId());
            Optional<TaskOutcome> existing = submittedOutcome(tx, task.id());
            if (existing.isPresent()) {
                return existing.get();
            }
            UUID responseId = insertResponse(tx, tenant, task, aggregated.kind(), aggregated.text(), "system", null,
                    null, aggregation.model().orElse(null));
            aggregation.usage().ifPresent(usage -> recordCost(tx, responseId, usage));
            insertClaims(tx, tenant, task.graphId(), responseId, aggregated.claims());
            setState(tx, task.id(), aggregated.kind().equals("declined") ? "declined" : "submitted");
            Map<String, String> details = new LinkedHashMap<>();
            details.put("kind", aggregated.kind());
            details.put("producedBy", "system");
            details.put("aggregator", aggregation.aggregator());
            aggregation.fallback().ifPresent(why -> details.put("fallback", why));
            audit(tx, tenant, "system", null, task.assigneeNode(), "response.submitted", "response", responseId, details);
            return new TaskOutcome(task.id(), aggregated.kind(), responseId);
        });
    }

    private List<ChildResult> childResults(JdbcClient tx, UUID taskId) {
        record Child(UUID taskId, String title, String state, String reason, UUID responseId, String kind, String answer) {}
        List<Child> children = tx.sql("""
                        select t.id, n.title, t.state, t.routing_decision ->> 'reason' as reason,
                               r.id as response_id, r.kind, r.answer
                        from tasks t
                        join nodes n on n.id = t.assignee_node_id
                        left join responses r on r.task_id = t.id and r.status = 'submitted'
                        where t.parent_task_id = ?
                        order by t.created_at, t.id
                        """)
                .param(taskId)
                .query((rs, row) -> new Child(rs.getObject("id", UUID.class), rs.getString("title"), rs.getString("state"),
                        rs.getString("reason"), rs.getObject("response_id", UUID.class), rs.getString("kind"),
                        rs.getString("answer")))
                .list();

        List<UUID> responseIds = children.stream().map(Child::responseId).filter(Objects::nonNull).toList();
        Map<UUID, List<StoredClaim>> claims = responseIds.isEmpty() ? Map.of() : tx.sql("""
                        select response_id, id, text, label, categories from claims
                        where response_id = any (?::uuid[]) order by response_id, ordinal
                        """)
                .param(uuidArray(responseIds))
                .query((rs, row) -> Map.entry(rs.getObject("response_id", UUID.class), new StoredClaim(
                        rs.getObject("id", UUID.class), rs.getString("text"),
                        SensitivityLabel.fromDbValue(rs.getString("label")), textArray(rs.getArray("categories")))))
                .list().stream()
                .collect(Collectors.groupingBy(Map.Entry::getKey, LinkedHashMap::new,
                        Collectors.mapping(Map.Entry::getValue, Collectors.toList())));

        return children.stream().map(child -> {
            if (child.responseId() != null) {
                return new ChildResult(child.title(), child.kind(), Optional.of(child.answer()),
                        claims.getOrDefault(child.responseId(), List.of()));
            }
            String outcome = switch (child.state()) {
                case "declined" -> "declined";
                case "cancelled" -> "failed";
                default -> "timed_out";
            };
            return new ChildResult(child.title(), outcome, Optional.ofNullable(child.reason()), List.of());
        }).toList();
    }

    @Override
    public void closeCase(UUID tenantId, UUID caseId, TaskOutcome rootOutcome) {
        String status = switch (rootOutcome.kind()) {
            case "answer" -> "answered";
            case "partial" -> "partially_answered";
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
                            select c.asker_user_id, c.status, r.answer
                            from cases c left join responses r on r.id = c.final_response_id
                            where c.id = ? and c.status <> 'open'
                            """)
                    .param(caseId)
                    .query((rs, row) -> new CaseResultNotice(tenantId, caseId, rs.getObject("asker_user_id", UUID.class),
                            rs.getString("status"), Optional.ofNullable(rs.getString("answer")), channelRef))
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

    private record Task(UUID id, UUID caseId, UUID graphId, UUID assigneeNode, String question, UUID asker,
            String routingAction, String routingReason, long slaMillis) {

        boolean routed() {
            return routingAction != null;
        }
    }

    private record RoutingInput(Task task, RoutingContext context, Optional<ProviderConfig> routerProvider) {}

    private static final String TASK_QUERY = """
            select t.id, t.case_id, t.graph_id, t.assignee_node_id, t.question, c.asker_user_id,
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
                rs.getString("question"), rs.getObject("asker_user_id", UUID.class), rs.getString("action"),
                rs.getString("reason"), rs.getLong("sla_ms"));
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
        UUID id = Uuid7.generate();
        tx.sql("""
                        insert into responses (id, tenant_id, graph_id, task_id, author_node_id, version, status, kind,
                                               answer, confidence, produced_by, approved_by_user_id, model, submitted_at)
                        values (?, ?, ?, ?, ?, (select coalesce(max(version), 0) + 1 from responses where task_id = ?),
                                'submitted', ?, ?, ?, ?, ?, ?, now())
                        """)
                .params(id, tenant.value(), task.graphId(), task.id(), task.assigneeNode(), task.id(), kind, answer,
                        confidence, producedBy, approvedBy, model)
                .update();
        return id;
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

    private static void insertClaims(JdbcClient tx, TenantId tenant, UUID graphId, UUID responseId, List<ClaimDraft> claims) {
        for (int ordinal = 0; ordinal < claims.size(); ordinal++) {
            ClaimDraft claim = claims.get(ordinal);
            tx.sql("""
                            insert into claims (id, tenant_id, graph_id, response_id, ordinal, text, label, categories,
                                                sources, derived_from_claim_ids)
                            values (?, ?, ?, ?, ?, ?, ?, ?::text[], ?::jsonb, ?::uuid[])
                            """)
                    .params(Uuid7.generate(), tenant.value(), graphId, responseId, ordinal, claim.text(),
                            claim.label().dbValue(), "{" + String.join(",", claim.categories()) + "}",
                            Json.objects(claim.sources()), uuidArray(claim.derivedFrom()))
                    .update();
        }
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
