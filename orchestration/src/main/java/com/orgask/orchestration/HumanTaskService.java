package com.orgask.orchestration;

import com.orgask.core.TenantId;
import com.orgask.core.UserId;
import com.orgask.orchestration.workflow.HumanAnswer;
import com.orgask.orchestration.workflow.TaskWorkflow;
import com.orgask.orchestration.workflow.WorkflowIds;
import com.orgask.persistence.TenantTransactions;
import io.temporal.client.WorkflowClient;
import io.temporal.client.WorkflowNotFoundException;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/** A person's open questions (FR-C1) and their answers. */
public final class HumanTaskService {

    public static final int MAX_ANSWER_LENGTH = 8000;

    private final TenantTransactions transactions;
    private final WorkflowClient workflows;

    public HumanTaskService(TenantTransactions transactions, WorkflowClient workflows) {
        this.transactions = Objects.requireNonNull(transactions);
        this.workflows = Objects.requireNonNull(workflows);
    }

    public List<HumanTaskView> inbox(TenantId tenant, UserId user) {
        return transactions.inTenant(tenant, tx -> tx.sql("""
                        select h.id, t.case_id, h.task_id, n.title, t.question, h.status, h.due_at, h.created_at
                        from hitl_requests h
                        join tasks t on t.id = h.task_id
                        join nodes n on n.id = t.assignee_node_id
                        where h.recipient_user_id = ? and h.status in ('pending', 'escalated')
                          and t.state in ('awaiting_human', 'escalated')
                        order by h.created_at, h.id
                        """)
                .param(user.value())
                .query((rs, row) -> new HumanTaskView(rs.getObject("id", UUID.class), rs.getObject("case_id", UUID.class),
                        rs.getObject("task_id", UUID.class), rs.getString("title"), rs.getString("question"),
                        rs.getString("status"), CaseService.instant(rs, "due_at"), CaseService.instant(rs, "created_at")))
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
        record Request(UUID taskId, UUID recipient, String status, String taskState) {}
        Request request = transactions.inTenant(tenant, tx -> tx.sql("""
                        select h.task_id, h.recipient_user_id, h.status, t.state
                        from hitl_requests h join tasks t on t.id = h.task_id
                        where h.id = ?
                        """)
                .param(requestId)
                .query((rs, row) -> new Request(rs.getObject("task_id", UUID.class),
                        rs.getObject("recipient_user_id", UUID.class), rs.getString("status"), rs.getString("state")))
                .optional()
                .filter(r -> r.recipient().equals(user.value()))
                .orElseThrow(() -> new NotFoundException("no request " + requestId)));
        if (!List.of("pending", "escalated").contains(request.status())
                || !List.of("awaiting_human", "escalated").contains(request.taskState())) {
            throw new ConflictException("request " + requestId + " is no longer open");
        }
        try {
            workflows.newWorkflowStub(TaskWorkflow.class, WorkflowIds.forTask(request.taskId()))
                    .answer(new HumanAnswer(requestId, user.value(), text.strip(), declined));
        } catch (WorkflowNotFoundException e) {
            throw new ConflictException("request " + requestId + " is no longer open");
        }
    }
}
