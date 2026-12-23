package com.orgask.orchestration.hold;

import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/** What the reviewer decided (ADR-0022 §3). */
public sealed interface HoldDecision {

    UUID reviewer();

    /** The answer goes up unchanged, with the reviewer as approver. */
    record Approve(UUID reviewer) implements HoldDecision {

        public Approve {
            Objects.requireNonNull(reviewer, "reviewer");
        }
    }

    /** The reviewer's text goes up instead of the held claims. */
    record Rewrite(UUID reviewer, String text) implements HoldDecision {

        public static final int MAX_TEXT = 3000;

        public Rewrite {
            Objects.requireNonNull(reviewer, "reviewer");
            Objects.requireNonNull(text, "text");
            if (text.isBlank()) {
                throw new IllegalArgumentException("the answer must not be blank");
            }
            if (text.length() > MAX_TEXT) {
                throw new IllegalArgumentException("the answer is longer than " + MAX_TEXT + " characters");
            }
        }
    }

    /**
     * A decision on tool-based claims (ADR-0025 §4): an action for each held claim; a held claim without one is
     * withheld. The only decision a {@code tool_data} hold accepts.
     *
     * @param choices by claim id; at least one
     */
    record PerClaim(UUID reviewer, Map<UUID, ClaimChoice> choices) implements HoldDecision {
        public PerClaim {
            Objects.requireNonNull(reviewer, "reviewer");
            choices = Map.copyOf(choices);
            if (choices.isEmpty()) {
                throw new IllegalArgumentException("a per-claim decision decides at least one claim");
            }
        }
    }
}
