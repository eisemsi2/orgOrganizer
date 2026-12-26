package com.orgask.orchestration.workflow;

import java.util.UUID;

/**
 * The result of answering at a node that may hold: aggregating (ADR-0022 §8) or an agent's answer with tool data
 * (ADR-0025 §4). Either the answer went up, or it is held for review and the workflow must wait.
 *
 * @param submitted  the outcome when the answer went up at once; null when held
 * @param holdId     the hold, when held
 * @param requestId  the review request sent to the node's holder, when held
 * @param slaMillis  how long the reviewer has before a reminder, when held
 * @param onTimeout  the hold's timeout action ({@code TimeoutAction} name), when held
 */
public record AggregateResult(TaskOutcome submitted, UUID holdId, UUID requestId, long slaMillis, String onTimeout) {

    public static AggregateResult wentUp(TaskOutcome outcome) {
        return new AggregateResult(outcome, null, null, 0, null);
    }

    public static AggregateResult held(UUID holdId, UUID requestId, long slaMillis, String onTimeout) {
        return new AggregateResult(null, holdId, requestId, slaMillis, onTimeout);
    }
}
