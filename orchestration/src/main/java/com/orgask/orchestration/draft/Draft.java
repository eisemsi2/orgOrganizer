package com.orgask.orchestration.draft;

import com.orgask.orchestration.StoredClaim;
import java.util.List;
import java.util.Objects;

/**
 * An agent's draft at a hybrid node, as stored (ADR-0023 §1): the response text and its claims.
 *
 * @param nodeTitle the node the agent drafted for, used in notes and sources
 * @param text      the draft's readable answer
 * @param claims    the draft's stored claims, in order
 */
public record Draft(String nodeTitle, String text, List<StoredClaim> claims) {

    public Draft {
        Objects.requireNonNull(nodeTitle, "nodeTitle");
        Objects.requireNonNull(text, "text");
        claims = List.copyOf(claims);
    }
}
