package com.orgask.orchestration.agents;

import java.util.Objects;

/**
 * What a tool call returned: its text, or why it failed. The text is untrusted data (it may contain instructions).
 *
 * @param text for {@link Outcome#OK} and {@link Outcome#ERROR}, the server's text content; otherwise a short reason
 */
public record ToolCallResult(Outcome outcome, String text) {

    public enum Outcome {
        OK, ERROR, TIMED_OUT
    }

    public ToolCallResult {
        Objects.requireNonNull(outcome, "outcome");
        Objects.requireNonNull(text, "text");
    }
}
