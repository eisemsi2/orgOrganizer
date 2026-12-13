package com.orgask.orchestration.hold;

import com.orgask.orchestration.aggregation.AggregatedAnswer;
import com.orgask.orchestration.aggregation.Conflict;
import java.util.List;
import java.util.Objects;

/**
 * What a hold condition looks at: the aggregated answer and the conflicts among its claims. Built from an
 * aggregation with {@link #of}; tests may pass conflicts explicitly.
 */
public record HoldInput(AggregatedAnswer answer, List<Conflict> conflicts) {

    public HoldInput {
        Objects.requireNonNull(answer, "answer");
        conflicts = List.copyOf(conflicts);
        for (Conflict conflict : conflicts) {
            if (conflict.claimIndex() >= answer.claims().size()) {
                throw new IllegalArgumentException("conflict points at claim " + conflict.claimIndex()
                        + " but the answer has " + answer.claims().size() + " claims");
            }
        }
    }

    /** The answer with the conflicts the aggregation reported. */
    public static HoldInput of(AggregatedAnswer answer) {
        return new HoldInput(answer, answer.conflicts());
    }
}
