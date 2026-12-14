package com.orgask.orchestration.workflow;

import java.util.List;
import java.util.UUID;

/**
 * The routing decision as the workflow needs it.
 *
 * @param action        {@code DELEGATE}, {@code ASK_HUMAN}, {@code DRAFT_FOR_HUMAN}, {@code ANSWER_WITH_AGENT} or
 *                      {@code DECLINE}
 * @param assigneeNode  the node this task is assigned to
 * @param childTaskIds  tasks created for a delegation
 * @param requestId     the human request created for {@code ASK_HUMAN}
 * @param slaMillis     how long the human has before a reminder (also for {@code DRAFT_FOR_HUMAN}, whose request
 *                      the draft activity creates)
 * @param childDeadlineEpochMillis for {@code DELEGATE}: the children's deadline, earlier by the time this node
 *                      keeps back for a review (ADR-0022 §4); null otherwise, and in routes recorded before
 *                      ADR-0022, where the workflow falls back to {@link TaskInput#childDeadlineEpochMillis()}
 */
public record RouteResult(
        String action,
        String reason,
        UUID assigneeNode,
        List<UUID> childTaskIds,
        UUID requestId,
        long slaMillis,
        Long childDeadlineEpochMillis) {

    public static final String DELEGATE = "DELEGATE";
    public static final String ASK_HUMAN = "ASK_HUMAN";
    /** A hybrid node at L1 or above: its agent drafts, then its holder is asked (ADR-0023). */
    public static final String DRAFT_FOR_HUMAN = "DRAFT_FOR_HUMAN";
    public static final String ANSWER_WITH_AGENT = "ANSWER_WITH_AGENT";
    public static final String DECLINE = "DECLINE";

    public RouteResult {
        childTaskIds = childTaskIds == null ? List.of() : List.copyOf(childTaskIds);
    }
}
