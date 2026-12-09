package com.orgask.orchestration;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * A case with its task tree, as its asker and case viewers see it. Nullable fields are absent until set.
 *
 * @param finalAnswer the root task's submitted answer, once the case is closed
 */
public record CaseView(
        UUID id,
        UUID originNodeId,
        UUID askerUserId,
        String question,
        String status,
        Instant createdAt,
        Instant closedAt,
        String finalAnswer,
        List<TaskView> tasks) {

    public CaseView {
        tasks = List.copyOf(tasks);
    }

    /** One node's work in the case. {@code routingReason} explains the routing decision (NFR-14). */
    public record TaskView(
            UUID id,
            UUID parentTaskId,
            UUID nodeId,
            String nodeTitle,
            int depth,
            String state,
            String routingAction,
            String routingReason,
            String answer,
            String answerKind,
            String producedBy) {}
}
