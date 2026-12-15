package com.orgask.orchestration.aggregation;

import com.orgask.orchestration.Gap;
import com.orgask.orchestration.StoredClaim;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * What one delegated task produced.
 *
 * @param outcome  {@code answer}, {@code partial}, {@code declined}, {@code timed_out} or {@code failed}
 * @param answer   the submitted answer text, or the reason the node declined
 * @param gaps     the gaps its response reported, its own and those carried up from below (ADR-0024)
 */
public record ChildResult(String nodeTitle, String outcome, Optional<String> answer, List<StoredClaim> claims,
        List<Gap> gaps) {

    public ChildResult {
        Objects.requireNonNull(nodeTitle, "nodeTitle");
        Objects.requireNonNull(outcome, "outcome");
        Objects.requireNonNull(answer, "answer");
        claims = List.copyOf(claims);
        gaps = List.copyOf(gaps);
    }

    /** A child whose response reported no gaps. */
    public ChildResult(String nodeTitle, String outcome, Optional<String> answer, List<StoredClaim> claims) {
        this(nodeTitle, outcome, answer, claims, List.of());
    }

    public boolean answered() {
        return outcome.equals("answer") || outcome.equals("partial");
    }
}
