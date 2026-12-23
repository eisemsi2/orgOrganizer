package com.orgask.llm;

import java.util.List;
import java.util.Objects;

/** The model's reply in a tool round: the tools it wants called, or none when it is done. */
public record ToolTurn(List<LlmToolCall> calls, String model, TokenUsage usage) {

    public ToolTurn {
        calls = List.copyOf(calls);
        Objects.requireNonNull(model, "model");
        Objects.requireNonNull(usage, "usage");
    }

    /** No calls: the model has what it needs, and the caller asks for the final answer. */
    public boolean finished() {
        return calls.isEmpty();
    }
}
