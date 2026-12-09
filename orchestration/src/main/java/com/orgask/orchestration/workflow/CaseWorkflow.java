package com.orgask.orchestration.workflow;

import io.temporal.workflow.WorkflowInterface;
import io.temporal.workflow.WorkflowMethod;

/** One case: runs the root task at the origin node, then closes the case with its result. */
@WorkflowInterface
public interface CaseWorkflow {

    @WorkflowMethod
    TaskOutcome run(CaseInput input);
}
