package com.orgask.llm;

import java.util.Objects;

/** What OrgAsk answers to one tool call: the (capped, delimited) output, or an error message. */
public record ToolResult(String callId, String content) {

    public ToolResult {
        Objects.requireNonNull(callId, "callId");
        Objects.requireNonNull(content, "content");
    }
}
