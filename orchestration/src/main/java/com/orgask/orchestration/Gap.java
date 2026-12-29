package com.orgask.orchestration;

import java.util.Locale;
import java.util.Objects;

/**
 * A part of a question that a node did not answer (ADR-0024). Gaps restate the question, never the charter, and are
 * visible wherever the answer is.
 *
 * @param node   the title of the node the gap is about
 * @param reason why that part has no answer
 * @param text   what was not covered, or why the node didn't answer; may be empty; at most {@link #MAX_TEXT}
 */
public record Gap(String node, Reason reason, String text) {

    /** Must match the check on {@code responses.gaps} (V12, last changed in V19). */
    public static final int MAX_TEXT = 300;

    public enum Reason {
        NOT_COVERED, DECLINED, TIMED_OUT, FAILED,
        /** A part of the question the router asked nobody about (#48), in the words of the question; may be blank. */
        NOT_ASKED,
        /** Tool-based statements their reviewer withheld, or nobody reviewed in time (ADR-0025 §4). Counted, never quoted. */
        WITHHELD;

        /** The value stored in {@code responses.gaps}, e.g. {@code not_covered}. */
        public String dbValue() {
            return name().toLowerCase(Locale.ROOT);
        }
    }

    public Gap {
        Objects.requireNonNull(node, "node");
        Objects.requireNonNull(reason, "reason");
        Objects.requireNonNull(text, "text");
        if (text.length() > MAX_TEXT) {
            throw new IllegalArgumentException("text must be at most " + MAX_TEXT + " characters");
        }
        if (node.isBlank()) {
            throw new IllegalArgumentException("node must not be blank");
        }
    }

    /**
     * A gap from untrusted or long text: stripped, line breaks collapsed to one space, and cut to {@link #MAX_TEXT}
     * characters ending in "…" when longer.
     */
    public static Gap of(String node, Reason reason, String text) {
        Objects.requireNonNull(node, "node");
        Objects.requireNonNull(reason, "reason");
        Objects.requireNonNull(text, "text");
        String stripped = text.strip().replaceAll("\\s*\\R\\s*", " ");
        if (stripped.length() > MAX_TEXT) {
            stripped = stripped.substring(0, MAX_TEXT - 1) + "…";
        }
        return new Gap(node, reason, stripped);
    }
}
