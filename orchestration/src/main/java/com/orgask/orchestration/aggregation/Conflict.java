package com.orgask.orchestration.aggregation;

/**
 * A conflict in an aggregated answer (ADR-0021, ADR-0022): the claim at {@code claimIndex} states the disagreement
 * and derives from the claims on each side.
 *
 * @param confidence how sure the model is that the claims really contradict each other, 0 to 1. Shown to the
 *                   reviewer; never used to decide whether to hold.
 */
public record Conflict(int claimIndex, double confidence) {

    public Conflict {
        if (claimIndex < 0) {
            throw new IllegalArgumentException("claimIndex must not be negative");
        }
        if (!(confidence >= 0 && confidence <= 1)) {
            throw new IllegalArgumentException("confidence must be between 0 and 1");
        }
    }
}
