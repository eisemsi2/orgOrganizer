package com.orgask.llm;

import java.util.List;
import java.util.Objects;

/**
 * One tool round (ADR-0025 §3): the model sees the instructions, the input, the tools and every earlier round, and
 * either calls tools or is done. The final answer is a separate {@link LlmClient#complete} call with no tools.
 *
 * @param instructions    written by OrgAsk, trusted
 * @param input           may contain untrusted text
 * @param exchanges       earlier rounds, oldest first
 */
public record ToolConversation(String model, ReasoningEffort effort, String instructions, String input,
        List<LlmTool> tools, List<ToolExchange> exchanges, int maxOutputTokens) {

    public ToolConversation {
        Objects.requireNonNull(model, "model");
        Objects.requireNonNull(effort, "effort");
        Objects.requireNonNull(instructions, "instructions");
        Objects.requireNonNull(input, "input");
        tools = List.copyOf(tools);
        exchanges = List.copyOf(exchanges);
        if (model.isBlank()) {
            throw new IllegalArgumentException("model is blank");
        }
        if (maxOutputTokens <= 0) {
            throw new IllegalArgumentException("maxOutputTokens must be positive");
        }
    }
}
