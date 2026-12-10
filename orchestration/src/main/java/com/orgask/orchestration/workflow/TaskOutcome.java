package com.orgask.orchestration.workflow;

import java.util.UUID;

/**
 * How a task ended.
 *
 * @param kind       {@code answer}, {@code partial}, {@code declined}, {@code timed_out} or {@code failed}
 * @param responseId the submitted response, if the task produced one
 */
public record TaskOutcome(UUID taskId, String kind, UUID responseId) {

    public static TaskOutcome withoutResponse(UUID taskId, String kind) {
        return new TaskOutcome(taskId, kind, null);
    }
}
