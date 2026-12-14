package com.orgask.orchestration.workflow;

import io.temporal.workflow.SignalMethod;
import io.temporal.workflow.WorkflowInterface;
import io.temporal.workflow.WorkflowMethod;

/** One node's work inside a case: route, then delegate, ask a human, let the agent answer, or decline. */
@WorkflowInterface
public interface TaskWorkflow {

    @WorkflowMethod
    TaskOutcome run(TaskInput input);

    /** A person answered (or declined) a human request of this task. */
    @SignalMethod
    void answer(HumanAnswer answer);

    /** A reviewer decided on this task's held answer (ADR-0022 §3). */
    @SignalMethod
    void decide(ReviewDecision decision);
}
