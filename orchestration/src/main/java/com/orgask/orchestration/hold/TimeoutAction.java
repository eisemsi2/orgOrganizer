package com.orgask.orchestration.hold;

import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

/**
 * What goes up when a hold's window ends without a decision (ADR-0022 §5). Strategy pattern, one strategy per
 * constant. Constants are declared from least to most strict: when several conditions triggered, the strictest wins.
 */
public enum TimeoutAction {

    /** Everything goes up unchanged, with a note that it wasn't reviewed. */
    RELEASE_MARKED {
        @Override
        public Release apply(int claimCount, Set<Integer> heldClaims, String nodeTitle) {
            check(claimCount, heldClaims, nodeTitle);
            return new Release(true, allClaims(claimCount),
                    "Not reviewed: %s held this answer for review, but nobody decided before the deadline."
                            .formatted(nodeTitle));
        }
    },

    /** Only the claims that weren't held go up, with a note saying how many were withheld. */
    WITHHOLD_HELD {
        @Override
        public Release apply(int claimCount, Set<Integer> heldClaims, String nodeTitle) {
            check(claimCount, heldClaims, nodeTitle);
            if (heldClaims.isEmpty()) {
                // A condition that holds the answer but no claim (e.g. gaps, later): there is nothing to withhold,
                // so everything goes up, marked as not reviewed. Never "0 statements withheld".
                return RELEASE_MARKED.apply(claimCount, heldClaims, nodeTitle);
            }
            Set<Integer> kept = new HashSet<>(allClaims(claimCount));
            kept.removeAll(heldClaims);
            String note = "%s withheld pending review at %s.".formatted(statements(heldClaims.size()), nodeTitle);
            // Every claim held: nothing is left to send, so the node goes up as a gap with the note.
            return new Release(!kept.isEmpty(), kept, note);
        }
    },

    /** Nothing goes up: the node is reported as a gap. */
    WITHHOLD_ALL {
        @Override
        public Release apply(int claimCount, Set<Integer> heldClaims, String nodeTitle) {
            check(claimCount, heldClaims, nodeTitle);
            return new Release(false, Set.of(), "Held for review at %s, not released.".formatted(nodeTitle));
        }
    };

    /**
     * Notes never quote a held claim: they go to people who may not be cleared for it. They name the node, not the
     * person, because the hold belongs to the position and may have been escalated.
     *
     * @param claimCount number of claims in the aggregated answer (indexes 0 … claimCount-1)
     * @param heldClaims indexes of the held claims
     * @param nodeTitle  the node whose review didn't happen, for the note
     */
    public abstract Release apply(int claimCount, Set<Integer> heldClaims, String nodeTitle);

    /**
     * The strictest of the given actions. Constants are declared from least to most strict, and an enum's natural
     * order is its declaration order, so the strictest is the maximum. At least one action is required.
     */
    public static TimeoutAction strictest(Collection<TimeoutAction> actions) {
        if (actions.isEmpty()) {
            throw new IllegalArgumentException("there is no strictest of no actions");
        }
        return Collections.max(actions);
    }

    /** Shared by every strategy: a held index outside the answer is a bug in the caller, never silently ignored. */
    private static void check(int claimCount, Set<Integer> heldClaims, String nodeTitle) {
        Objects.requireNonNull(nodeTitle, "nodeTitle");
        if (claimCount < 0) {
            throw new IllegalArgumentException("claimCount must not be negative");
        }
        for (int index : heldClaims) {
            if (index < 0 || index >= claimCount) {
                throw new IllegalArgumentException(
                        "held claim " + index + " is not in an answer of " + claimCount + " claims");
            }
        }
    }

    private static Set<Integer> allClaims(int claimCount) {
        return IntStream.range(0, claimCount).boxed().collect(Collectors.toUnmodifiableSet());
    }

    private static String statements(int count) {
        return count == 1 ? "1 statement" : count + " statements";
    }

    /**
     * The result of a timeout action.
     *
     * @param releasesAnswer false when nothing goes up (the node becomes a gap)
     * @param keptClaims     indexes of the claims that go up; empty when nothing goes up
     * @param note           what the asker reads about the missing review
     */
    public record Release(boolean releasesAnswer, Set<Integer> keptClaims, String note) {

        public Release {
            keptClaims = Set.copyOf(keptClaims);
            Objects.requireNonNull(note, "note");
            if (!releasesAnswer && !keptClaims.isEmpty()) {
                throw new IllegalArgumentException("a release that sends nothing up keeps no claims");
            }
        }
    }
}
