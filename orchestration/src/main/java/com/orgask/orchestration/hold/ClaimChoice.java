package com.orgask.orchestration.hold;

import java.util.Objects;

/**
 * A holder's decision on one held tool-based claim (ADR-0025 §4).
 *
 * @param text the holder's statement for {@link Action#REWRITE}, stripped; null for the other actions
 */
public record ClaimChoice(Action action, String text) {

    public enum Action {
        /** Goes up as written, with the holder recorded as approver. */
        APPROVE,
        /** The holder's text goes up instead, keeping the claim's label and categories. */
        REWRITE,
        /** Doesn't go up; counted in a {@code withheld} gap. */
        WITHHOLD;

        /** The value stored in {@code hold_claim_decisions.action}. */
        public String dbValue() {
            return name().toLowerCase(java.util.Locale.ROOT);
        }
    }

    public ClaimChoice {
        Objects.requireNonNull(action, "action");
        if (action == Action.REWRITE) {
            Objects.requireNonNull(text, "text");
            text = text.strip();
            if (text.isEmpty()) {
                throw new IllegalArgumentException("a rewrite needs text");
            }
            if (text.length() > HoldDecision.Rewrite.MAX_TEXT) {
                throw new IllegalArgumentException("a rewrite is at most " + HoldDecision.Rewrite.MAX_TEXT + " characters");
            }
        } else if (text != null) {
            throw new IllegalArgumentException("only a rewrite has text");
        }
    }

    public static ClaimChoice approve() {
        return new ClaimChoice(Action.APPROVE, null);
    }

    public static ClaimChoice rewrite(String text) {
        return new ClaimChoice(Action.REWRITE, text);
    }

    public static ClaimChoice withhold() {
        return new ClaimChoice(Action.WITHHOLD, null);
    }
}
