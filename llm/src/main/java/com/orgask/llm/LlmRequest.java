package com.orgask.llm;

import java.util.Objects;

/**
 * One model call.
 *
 * @param model           provider model id, e.g. {@code muse-ember-1.1}
 * @param effort          reasoning effort, always sent
 * @param instructions    what the model must do (sent as the developer message); written by OrgAsk, trusted
 * @param input           the data to work on (sent as the user message); may contain untrusted text, which the
 *                        instructions must tell the model to treat as data
 * @param output          the schema the answer must match
 * @param maxOutputTokens upper bound for the answer including reasoning tokens
 */
public record LlmRequest(String model, ReasoningEffort effort, String instructions, String input, OutputSchema output,
        int maxOutputTokens) {

    public LlmRequest {
        Objects.requireNonNull(model, "model");
        Objects.requireNonNull(effort, "effort");
        Objects.requireNonNull(instructions, "instructions");
        Objects.requireNonNull(input, "input");
        Objects.requireNonNull(output, "output");
        if (model.isBlank()) {
            throw new IllegalArgumentException("model is blank");
        }
        if (maxOutputTokens <= 0) {
            throw new IllegalArgumentException("maxOutputTokens must be positive");
        }
    }
}
