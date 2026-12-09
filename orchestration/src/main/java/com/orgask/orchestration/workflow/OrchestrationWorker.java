package com.orgask.orchestration.workflow;

import io.temporal.worker.Worker;
import io.temporal.worker.WorkerFactory;

/** Registers the case workflows and their activities on the case task queue. */
public final class OrchestrationWorker {

    private OrchestrationWorker() {}

    public static Worker register(WorkerFactory factory, CaseActivities activities) {
        Worker worker = factory.newWorker(WorkflowIds.TASK_QUEUE);
        worker.registerWorkflowImplementationTypes(CaseWorkflowImpl.class, TaskWorkflowImpl.class);
        worker.registerActivitiesImplementations(activities);
        return worker;
    }
}
