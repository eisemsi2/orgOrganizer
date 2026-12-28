package com.orgask.orchestration.aggregation;

import com.orgask.orchestration.ClaimDraft;
import com.orgask.orchestration.Gap;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * @param kind      {@code answer} (every child answered), {@code partial} or {@code declined} (nobody answered)
 * @param text      the answer body; the gaps are not in it, but rendered from {@code gaps} where it is shown
 * @param conflicts which claims state a disagreement; only the LLM aggregator finds any
 * @param gaps      what is missing below this node, carried up and computed from task data (ADR-0024)
 */
public record AggregatedAnswer(String kind, String text, List<ClaimDraft> claims, List<Conflict> conflicts,
        List<Gap> gaps) {

    public AggregatedAnswer {
        Objects.requireNonNull(kind, "kind");
        Objects.requireNonNull(text, "text");
        claims = List.copyOf(claims);
        conflicts = List.copyOf(conflicts);
        gaps = List.copyOf(gaps);
        for (Conflict conflict : conflicts) {
            if (conflict.claimIndex() >= claims.size()) {
                throw new IllegalArgumentException("a conflict points at claim " + conflict.claimIndex()
                        + " but the answer has " + claims.size() + " claims");
            }
        }
    }

    /** The same answer with this node's own gaps first; a full answer becomes partial (ADR-0024 §3a). */
    public AggregatedAnswer withOwnGaps(List<Gap> own) {
        if (own.isEmpty()) {
            return this;
        }
        List<Gap> all = new ArrayList<>(own);
        all.addAll(gaps);
        return new AggregatedAnswer(kind.equals("answer") ? "partial" : kind, text, claims, conflicts, all);
    }

    /** An answer without gaps. */
    public AggregatedAnswer(String kind, String text, List<ClaimDraft> claims, List<Conflict> conflicts) {
        this(kind, text, claims, conflicts, List.of());
    }

    /** An answer without conflicts or gaps. */
    public AggregatedAnswer(String kind, String text, List<ClaimDraft> claims) {
        this(kind, text, claims, List.of(), List.of());
    }
}
