package com.orgask.orchestration.workflow;

import io.temporal.activity.ActivityOptions;
import io.temporal.failure.ActivityFailure;
import io.temporal.failure.TemporalFailure;
import io.temporal.workflow.ChildWorkflowOptions;
import io.temporal.workflow.Workflow;
import java.time.Duration;
import java.util.List;

public class CaseWorkflowImpl implements CaseWorkflow {

    private final CaseActivities activities = Workflow.newActivityStub(CaseActivities.class,
            ActivityOptions.newBuilder()
                    .setStartToCloseTimeout(Duration.ofSeconds(30))
                    .setRetryOptions(Retries.DEFAULT)
                    .build());

    @Override
    public TaskOutcome run(CaseInput input) {
        TaskWorkflow root = Workflow.newChildWorkflowStub(TaskWorkflow.class, ChildWorkflowOptions.newBuilder()
                .setWorkflowId(WorkflowIds.forTask(input.rootTaskId()))
                .build());
        try {
            TaskOutcome outcome = root.run(new TaskInput(input.tenantId(), input.caseId(), input.rootTaskId(), 0,
                    input.limits(), input.deadlineEpochMillis(), List.of()));
            activities.closeCase(input.tenantId(), input.caseId(), outcome);
            notifyAsker(input);
            return outcome;
        } catch (TemporalFailure failure) {
            activities.failCase(input.tenantId(), input.caseId(), failure.getMessage());
            notifyAsker(input);
            throw failure;
        }
    }

    /**
     * Tells the asker how the case ended (FR-B13), best effort: a failure is logged, the case stays closed.
     * Versioned (ADR-0020): cases started before this step existed replay without it (see WorkflowReplayTest).
     */
    private void notifyAsker(CaseInput input) {
        if (Workflow.getVersion("notify-asker", Workflow.DEFAULT_VERSION, 1) == Workflow.DEFAULT_VERSION) {
            return;
        }
        try {
            activities.notifyAsker(input.tenantId(), input.caseId());
        } catch (ActivityFailure failure) {
            Workflow.getLogger(CaseWorkflowImpl.class).warn("Could not tell the asker of case {}", input.caseId(), failure);
        }
    }
}
