package com.orgask.orchestration;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * A case with its task tree, as its asker and case viewers see it. Nullable fields are absent until set.
 *
 * @param finalAnswer the root task's submitted answer, once the case is closed; without its gaps
 * @param gaps        what the final answer doesn't cover (ADR-0024); empty until closed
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
        List<GapView> gaps,
        List<TaskView> tasks) {

    public CaseView {
        gaps = List.copyOf(gaps);
        tasks = List.copyOf(tasks);
    }

    /**
     * One node's work in the case. {@code question} is what this node was asked: the tailored sub-question when an LLM
     * router delegated (FR-B3). {@code router}, {@code routingModel} and {@code routingReason} explain the routing
     * decision (NFR-14).
     */
    public record TaskView(
            UUID id,
            UUID parentTaskId,
            UUID nodeId,
            String nodeTitle,
            int depth,
            String question,
            String state,
            String routingAction,
            String routingReason,
            String router,
            String routingModel,
            String answer,
            String answerKind,
            String producedBy) {}
}
