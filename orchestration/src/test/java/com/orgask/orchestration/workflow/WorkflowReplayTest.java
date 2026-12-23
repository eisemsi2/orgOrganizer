package com.orgask.orchestration.workflow;

import io.temporal.common.WorkflowExecutionHistory;
import io.temporal.testing.WorkflowReplayer;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

/**
 * Workflows still running when OrgAsk is upgraded are replayed by the new code; a change that records different
 * steps breaks them (.claude/rules/workflows.md). These histories were recorded with earlier versions of the
 * workflows and must keep replaying. Record a new one when a workflow changes shape, and keep the old ones.
 *
 * <ul>
 *   <li>{@code case-answered-v0.json}: a case before ADR-0020 added {@code notifyAsker}.
 *   <li>{@code task-human-v0.json}: a human task before ADR-0020 made {@code notifyHuman} best effort.
 *   <li>{@code task-delegated-v0.json}: a delegating task before ADR-0022 moved its children's deadline earlier.
 *   <li>{@code task-held-v1.json}: a task whose answer was held (ADR-0022): reviewer reminded, then a rewrite.
 *   <li>{@code task-hybrid-v1.json}: a hybrid node at L2 (ADR-0023): the agent drafted, the holder was reminded,
 *       then approved the draft.
 *   <li>{@code task-agent-v0.json}: an agent node's answer before ADR-0025 could hold tool data for review.
 * </ul>
 */
class WorkflowReplayTest {

    @Test
    void aCaseFromBeforeTheAskerWasNotifiedStillReplays() throws Exception {
        WorkflowReplayer.replayWorkflowExecution(history("case-answered-v0.json"), CaseWorkflowImpl.class);
    }

    @Test
    void aHumanTaskFromBeforeNotificationsWereBestEffortStillReplays() throws Exception {
        WorkflowReplayer.replayWorkflowExecution(history("task-human-v0.json"), TaskWorkflowImpl.class);
    }

    @Test
    void aDelegatingTaskFromBeforeHoldsStillReplays() throws Exception {
        WorkflowReplayer.replayWorkflowExecution(history("task-delegated-v0.json"), TaskWorkflowImpl.class);
    }

    @Test
    void aHeldTaskStillReplays() throws Exception {
        WorkflowReplayer.replayWorkflowExecution(history("task-held-v1.json"), TaskWorkflowImpl.class);
    }

    @Test
    void aHybridTaskWhoseDraftWasApproved() throws Exception {
        WorkflowReplayer.replayWorkflowExecution(history("task-hybrid-v1.json"), TaskWorkflowImpl.class);
    }

    @Test
    void anAgentTaskFromBeforeToolHoldsStillReplays() throws Exception {
        WorkflowReplayer.replayWorkflowExecution(history("task-agent-v0.json"), TaskWorkflowImpl.class);
    }

        private static WorkflowExecutionHistory history(String name) throws IOException {
        try (InputStream in = WorkflowReplayTest.class.getResourceAsStream("/histories/" + name)) {
            if (in == null) {
                throw new IllegalStateException("missing history " + name);
            }
            return WorkflowExecutionHistory.fromJson(new String(in.readAllBytes(), StandardCharsets.UTF_8));
        }
    }
}
