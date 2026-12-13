package com.orgask.orchestration.hold;

import com.orgask.orchestration.ClaimDraft;
import com.orgask.orchestration.aggregation.Conflict;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * When a node's aggregated answer is held (ADR-0022 §2). Specification pattern: each condition is a small predicate
 * over the aggregation result, plus which claims it holds. Code decides, never the model.
 */
public enum HoldCondition {

    /**
     * The aggregation reported at least one conflict. Holds the conflict claims and every claim that derives from a
     * child claim one of the conflicts derives from (the claims on either side of the disagreement).
     */
    CONFLICT(TimeoutAction.RELEASE_MARKED) {
        @Override
        public boolean matches(HoldInput input) {
            return !input.conflicts().isEmpty();
        }

        @Override
        public Set<Integer> heldClaims(HoldInput input) {
            List<ClaimDraft> claims = input.answer().claims();

            // The child claims on either side: a conflict claim derives from the claims it says disagree.
            Set<UUID> disputed = new HashSet<>();
            for (Conflict conflict : input.conflicts()) {
                disputed.addAll(claims.get(conflict.claimIndex()).derivedFrom());
            }

            // Every claim built from a disputed child claim carries one side (or both) of the disagreement. The
            // conflict claims themselves are included, because they derive from the disputed claims too.
            Set<Integer> held = new HashSet<>();
            for (int i = 0; i < claims.size(); i++) {
                if (claims.get(i).derivedFrom().stream().anyMatch(disputed::contains)) {
                    held.add(i);
                }
            }
            return Set.copyOf(held);
        }
    };

    private final TimeoutAction defaultOnTimeout;

    HoldCondition(TimeoutAction defaultOnTimeout) {
        this.defaultOnTimeout = defaultOnTimeout;
    }

    /** Whether this condition holds the answer. */
    public abstract boolean matches(HoldInput input);

    /** Indexes into {@code input.answer().claims()} of the claims this condition holds; empty when it doesn't match. */
    public abstract Set<Integer> heldClaims(HoldInput input);

    /** What happens to the answer if nobody decides before the window ends, unless the policy says otherwise. */
    public TimeoutAction defaultOnTimeout() {
        return defaultOnTimeout;
    }
}
