package com.orgask.orchestration.workflow;

import java.util.List;
import java.util.UUID;

/**
 * Input of one task workflow.
 *
 * @param deadlineEpochMillis the task must finish by then; children get an earlier deadline
 * @param path                nodes already asked on the way here (cycle guard, FR-B7)
 */
public record TaskInput(
        UUID tenantId,
        UUID caseId,
        UUID taskId,
        int depth,
        CaseLimits limits,
        long deadlineEpochMillis,
        List<UUID> path) {

    /** Children must finish before their parent can aggregate: each level gets at most a minute less. */
    static final long MAX_CHILD_MARGIN_MILLIS = 60_000;

    public TaskInput {
        path = List.copyOf(path);
    }

    /**
     * The deadline of tasks delegated by this one: a pure function of the input, so the workflow and the
     * activity that stores {@code tasks.deadline} agree. Not named {@code getX}: see {@link Escalation}.
     */
    long childDeadlineEpochMillis() {
        return deadlineEpochMillis - Math.min(MAX_CHILD_MARGIN_MILLIS, limits.timeoutMillis() / 20);
    }
}
