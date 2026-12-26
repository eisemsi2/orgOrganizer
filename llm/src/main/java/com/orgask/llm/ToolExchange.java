package com.orgask.llm;

import java.util.List;

/** One earlier round: the calls the model made and OrgAsk's result for each, in order. */
public record ToolExchange(List<LlmToolCall> calls, List<ToolResult> results) {

    public ToolExchange {
        calls = List.copyOf(calls);
        results = List.copyOf(results);
    }
}
