package com.orgask.orchestration.aggregation;

import com.orgask.orchestration.ClaimDraft;
import java.util.List;
import java.util.Objects;

/**
 * @param kind      {@code answer} (every child answered), {@code partial} or {@code declined} (nobody answered)
 * @param conflicts which claims state a disagreement; only the LLM aggregator finds any
 */
public record AggregatedAnswer(String kind, String text, List<ClaimDraft> claims, List<Conflict> conflicts) {

    public AggregatedAnswer {
        Objects.requireNonNull(kind, "kind");
        Objects.requireNonNull(text, "text");
        claims = List.copyOf(claims);
        conflicts = List.copyOf(conflicts);
        for (Conflict conflict : conflicts) {
            if (conflict.claimIndex() >= claims.size()) {
                throw new IllegalArgumentException("a conflict points at claim " + conflict.claimIndex()
                        + " but the answer has " + claims.size() + " claims");
            }
        }
    }

    /** An answer without conflicts. */
    public AggregatedAnswer(String kind, String text, List<ClaimDraft> claims) {
        this(kind, text, claims, List.of());
    }
}
