package com.orgask.orchestration.aggregation;

import com.orgask.orchestration.Gap;
import com.orgask.orchestration.StoredClaim;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * What one delegated task produced.
 *
 * @param outcome  {@code answer}, {@code partial}, {@code declined}, {@code timed_out} or {@code failed}
 * @param answer   the submitted answer text, or the reason the node declined
 * @param gaps     the gaps its response reported, its own and those carried up from below (ADR-0024)
 * @param origins  per claim id, the nodes whose own answers it comes from, through every merge below (#27); a claim
 *                 missing here is taken to come from this child alone
 */
public record ChildResult(String nodeTitle, String outcome, Optional<String> answer, List<StoredClaim> claims,
        List<Gap> gaps, Map<UUID, Set<UUID>> origins) {

    public ChildResult {
        Objects.requireNonNull(nodeTitle, "nodeTitle");
        Objects.requireNonNull(outcome, "outcome");
        Objects.requireNonNull(answer, "answer");
        claims = List.copyOf(claims);
        gaps = List.copyOf(gaps);
        origins = Map.copyOf(origins);
    }

    /** A child whose claims' origins aren't known: each is taken to come from this child alone. */
    public ChildResult(String nodeTitle, String outcome, Optional<String> answer, List<StoredClaim> claims,
            List<Gap> gaps) {
        this(nodeTitle, outcome, answer, claims, gaps, Map.of());
    }

    /** A child whose response reported no gaps. */
    public ChildResult(String nodeTitle, String outcome, Optional<String> answer, List<StoredClaim> claims) {
        this(nodeTitle, outcome, answer, claims, List.of());
    }

    public boolean answered() {
        return outcome.equals("answer") || outcome.equals("partial");
    }
}
