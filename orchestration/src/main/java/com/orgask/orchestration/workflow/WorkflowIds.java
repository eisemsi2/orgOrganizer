package com.orgask.orchestration.workflow;

import java.util.UUID;

/** Temporal workflow ids and the task queue. Ids derive from database ids, so they are stable and unique. */
public final class WorkflowIds {

    public static final String TASK_QUEUE = "orgask-cases";

    private WorkflowIds() {}

    public static String forCase(UUID caseId) {
        return "case-" + caseId;
    }

    public static String forTask(UUID taskId) {
        return "task-" + taskId;
    }
}
