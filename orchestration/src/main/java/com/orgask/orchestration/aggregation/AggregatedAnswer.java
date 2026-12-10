package com.orgask.orchestration.aggregation;

import com.orgask.orchestration.ClaimDraft;
import java.util.List;
import java.util.Objects;

/** @param kind {@code answer} (every child answered), {@code partial} or {@code declined} (nobody answered) */
public record AggregatedAnswer(String kind, String text, List<ClaimDraft> claims) {

    public AggregatedAnswer {
        Objects.requireNonNull(kind, "kind");
        Objects.requireNonNull(text, "text");
        claims = List.copyOf(claims);
    }
}
