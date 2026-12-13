package com.orgask.orchestration.hold;

import java.util.Objects;
import java.util.Set;

/**
 * A decision to hold an answer: which conditions triggered, which claims are held, and what happens if nobody
 * decides before the window ends.
 */
public record Hold(Set<HoldCondition> triggered, Set<Integer> heldClaims, TimeoutAction onTimeout) {

    public Hold {
        triggered = Set.copyOf(triggered);
        heldClaims = Set.copyOf(heldClaims);
        Objects.requireNonNull(onTimeout, "onTimeout");
        if (triggered.isEmpty()) {
            throw new IllegalArgumentException("a hold needs at least one triggered condition");
        }
    }
}
