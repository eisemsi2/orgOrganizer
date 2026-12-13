package com.orgask.orchestration.hold;

import com.orgask.orchestration.ClaimDraft;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * A held answer as stored while it waits: what {@link FinalAnswer} needs to build what goes up.
 *
 * @param kind       the aggregated answer's kind ({@code answer} or {@code partial})
 * @param text       the aggregated text, as the reviewer saw it
 * @param claims     the draft's claims, in order, with their sources and derivation
 * @param heldClaims indexes into {@code claims} of the held ones
 * @param nodeTitle  the node that held it, named in notes
 * @param gaps       the "No answer from:" paragraph, when some children didn't answer
 */
public record HeldDraft(String kind, String text, List<ClaimDraft> claims, Set<Integer> heldClaims, String nodeTitle,
        Optional<String> gaps) {

    public HeldDraft {
        Objects.requireNonNull(kind, "kind");
        Objects.requireNonNull(text, "text");
        claims = List.copyOf(claims);
        heldClaims = Set.copyOf(heldClaims);
        Objects.requireNonNull(nodeTitle, "nodeTitle");
        Objects.requireNonNull(gaps, "gaps");
        for (int index : heldClaims) {
            if (index < 0 || index >= claims.size()) {
                throw new IllegalArgumentException("held claim " + index + " is not in the draft");
            }
        }
    }
}
