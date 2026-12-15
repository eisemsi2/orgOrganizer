package com.orgask.orchestration;

import com.orgask.authz.Authorizer;
import com.orgask.authz.Consistency;
import com.orgask.authz.ObjectRef;
import com.orgask.authz.SubjectRef;
import com.orgask.core.TenantId;
import com.orgask.core.UserId;
import com.orgask.core.Uuid7;
import com.orgask.graph.GraphNode;
import com.orgask.graph.OrgGraphQueries;
import com.orgask.orchestration.routing.RoutingDecision;
import com.orgask.orchestration.workflow.CaseInput;
import com.orgask.orchestration.workflow.CaseLimits;
import com.orgask.orchestration.workflow.CaseWorkflow;
import com.orgask.orchestration.workflow.WorkflowIds;
import com.orgask.persistence.TenantTransactions;
import io.temporal.client.WorkflowClient;
import io.temporal.client.WorkflowOptions;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;

/** Opens cases (FR-B1) and shows them to the people allowed to see them (ADR-0015). */
public final class CaseService {

    public static final int MAX_QUESTION_LENGTH = RoutingDecision.MAX_QUESTION_LENGTH;

    private final TenantTransactions transactions;
    private final Authorizer authorizer;
    private final WorkflowClient workflows;
    private final Clock clock;
    private final OrgGraphQueries graph = new OrgGraphQueries();

    public CaseService(TenantTransactions transactions, Authorizer authorizer, WorkflowClient workflows, Clock clock) {
        this.transactions = Objects.requireNonNull(transactions);
        this.authorizer = Objects.requireNonNull(authorizer);
        this.workflows = Objects.requireNonNull(workflows);
        this.clock = Objects.requireNonNull(clock);
    }

    /**
     * The limits of a case asked without its own: the tenant's default timeout if an admin set one (ADR-0022 §6),
     * else 3 days. The human SLA is at most the timeout, so a short default stays valid.
     */
    public CaseLimits defaultLimits(TenantId tenant) {
        Long timeout = transactions.inTenant(tenant, tx -> TenantSettingsService.defaultCaseTimeoutMillis(tx, tenant));
        return timeout == null ? CaseLimits.defaults() : withTimeout(timeout);
    }

    /**
     * The limits of a case whose asker chose only how long it runs (Slack's "Answer within"): the defaults, with that
     * timeout and a human SLA of at most it.
     */
    public CaseLimits defaultLimits(TenantId tenant, Duration timeout) {
        Objects.requireNonNull(tenant, "tenant");
        return withTimeout(timeout.toMillis());
    }

    private static CaseLimits withTimeout(long timeoutMillis) {
        CaseLimits defaults = CaseLimits.defaults();
        return new CaseLimits(defaults.maxDepth(), defaults.maxFanOut(), timeoutMillis,
                Math.min(defaults.humanSlaMillis(), timeoutMillis));
    }

    /**
     * Asks a question at a node the asker may ask at (their own node, any node they manage, or one that
     * lets them consult it), and starts the case workflow.
     *
     * @return the new case's id
     */
    public UUID ask(TenantId tenant, UserId asker, UUID originNodeId, String question, CaseLimits limits) {
        return ask(tenant, asker, originNodeId, question, limits, Map.of());
    }

    /**
     * Asks from a chat: {@code channelRef} says where the conversation lives ({@code cases.channel_ref}), so the
     * answer can be delivered there (FR-B13). It is stored with the case, before the workflow starts.
     */
    public UUID ask(TenantId tenant, UserId asker, UUID originNodeId, String question, CaseLimits limits,
            Map<String, String> channelRef) {
        Objects.requireNonNull(channelRef, "channelRef");
        if (question == null || question.isBlank()) {
            throw new IllegalArgumentException("the question is empty");
        }
        if (question.length() > MAX_QUESTION_LENGTH) {
            throw new IllegalArgumentException("the question is longer than " + MAX_QUESTION_LENGTH + " characters");
        }
        if (!authorizer.check(ObjectRef.of("node", originNodeId), "ask", SubjectRef.user(asker.value()),
                Consistency.fullyConsistent())) {
            throw new NotFoundException("no node " + originNodeId + " you can ask at");
        }

        UUID caseId = Uuid7.generate();
        UUID rootTaskId = Uuid7.generate();
        Instant deadline = clock.instant().plusMillis(limits.timeoutMillis());
        transactions.runInTenant(tenant, tx -> {
            GraphNode origin = graph.node(tx, originNodeId)
                    .filter(GraphNode::active)
                    .orElseThrow(() -> new NotFoundException("no node " + originNodeId + " you can ask at"));
            tx.sql("""
                            insert into cases (id, tenant_id, graph_id, origin_node_id, asker_user_id, question, limits,
                                               workflow_id, channel_ref)
                            values (?, ?, ?, ?, ?, ?, jsonb_build_object('max_depth', ?, 'max_fan_out', ?,
                                    'timeout_ms', ?, 'human_sla_ms', ?, 'deadline', ?::text), ?, ?::jsonb)
                            """)
                    .params(caseId, tenant.value(), origin.graphId(), originNodeId, asker.value(), question.strip(),
                            limits.maxDepth(), limits.maxFanOut(), limits.timeoutMillis(), limits.humanSlaMillis(),
                            deadline.toString(), WorkflowIds.forCase(caseId),
                            channelRef.isEmpty() ? null : Json.object(channelRef))
                    .update();
            tx.sql("""
                            insert into tasks (id, tenant_id, graph_id, case_id, assignee_node_id, question, depth, deadline)
                            values (?, ?, ?, ?, ?, ?, 0, ?)
                            """)
                    .params(rootTaskId, tenant.value(), origin.graphId(), caseId, originNodeId, question.strip(),
                            deadline.atOffset(ZoneOffset.UTC))
                    .update();
            tx.sql("""
                            insert into audit_events (tenant_id, actor_kind, actor_user_id, actor_node_id, action, object_type, object_id)
                            values (?, 'user', ?, ?, 'case.created', 'case', ?)
                            """)
                    .params(tenant.value(), asker.value(), originNodeId, caseId)
                    .update();
        });

        CaseWorkflow workflow = workflows.newWorkflowStub(CaseWorkflow.class, WorkflowOptions.newBuilder()
                .setWorkflowId(WorkflowIds.forCase(caseId))
                .setTaskQueue(WorkflowIds.TASK_QUEUE)
                .build());
        try {
            WorkflowClient.start(workflow::run,
                    new CaseInput(tenant.value(), caseId, rootTaskId, limits, deadline.toEpochMilli()));
        } catch (RuntimeException e) {
            transactions.runInTenant(tenant, tx -> tx.sql(
                            "update cases set status = 'failed', closed_at = now() where id = ? and status = 'open'")
                    .param(caseId).update());
            throw e;
        }
        return caseId;
    }

    /** The case, if the viewer is its asker or may view it (the asker sees it before SpiceDB has synced). */
    public CaseView view(TenantId tenant, UserId viewer, UUID caseId) {
        return transactions.inTenant(tenant, tx -> {
            CaseView view = tx.sql("""
                            select c.id, c.origin_node_id, c.asker_user_id, c.question, c.status, c.created_at, c.closed_at,
                                   r.answer as final_answer
                            from cases c left join responses r on r.id = c.final_response_id
                            where c.id = ?
                            """)
                    .param(caseId)
                    .query((rs, row) -> new CaseView(rs.getObject("id", UUID.class), rs.getObject("origin_node_id", UUID.class),
                            rs.getObject("asker_user_id", UUID.class), rs.getString("question"), rs.getString("status"),
                            instant(rs, "created_at"), instant(rs, "closed_at"), rs.getString("final_answer"),
                            List.of(), List.of()))
                    .optional()
                    .orElseThrow(() -> new NotFoundException("no case " + caseId));
            boolean allowed = view.askerUserId().equals(viewer.value())
                    || authorizer.check(ObjectRef.of("case", caseId), "view", SubjectRef.user(viewer.value()),
                            Consistency.fullyConsistent());
            if (!allowed) {
                throw new NotFoundException("no case " + caseId);
            }
            return new CaseView(view.id(), view.originNodeId(), view.askerUserId(), view.question(), view.status(),
                    view.createdAt(), view.closedAt(), view.finalAnswer(),
                    view.finalAnswer() == null ? List.of() : GapView.of(GapQueries.of(tx, finalResponse(tx, caseId))),
                    tasks(tx, caseId));
        });
    }

    private static UUID finalResponse(JdbcClient tx, UUID caseId) {
        return tx.sql("select final_response_id from cases where id = ?").param(caseId).query(UUID.class).single();
    }

    private static List<CaseView.TaskView> tasks(JdbcClient tx, UUID caseId) {
        return tx.sql("""
                        select t.id, t.parent_task_id, t.assignee_node_id, n.title, t.depth, t.question, t.state,
                               t.routing_decision ->> 'action' as action, t.routing_decision ->> 'reason' as reason,
                               t.routing_decision ->> 'router' as router, t.routing_decision ->> 'model' as model,
                               r.answer, r.kind, r.produced_by
                        from tasks t
                        join nodes n on n.id = t.assignee_node_id
                        left join responses r on r.task_id = t.id and r.status = 'submitted'
                        where t.case_id = ?
                        order by t.depth, t.created_at, t.id
                        """)
                .param(caseId)
                .query((rs, row) -> new CaseView.TaskView(rs.getObject("id", UUID.class),
                        rs.getObject("parent_task_id", UUID.class), rs.getObject("assignee_node_id", UUID.class),
                        rs.getString("title"), rs.getInt("depth"), rs.getString("question"), rs.getString("state"),
                        rs.getString("action"), rs.getString("reason"), rs.getString("router"), rs.getString("model"),
                        rs.getString("answer"), rs.getString("kind"), rs.getString("produced_by")))
                .list();
    }

    static Instant instant(ResultSet rs, String column) throws SQLException {
        OffsetDateTime value = rs.getObject(column, OffsetDateTime.class);
        return value == null ? null : value.toInstant();
    }
}
