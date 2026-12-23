package com.orgask.llm;

import java.util.Map;
import java.util.Objects;

/**
 * A tool offered to the model in a tool round (ADR-0025 §3), sent as a function. Not strict: tools come from MCP
 * servers, whose schemas rarely meet strict mode.
 *
 * @param parameters the tool's JSON Schema for its arguments
 */
public record LlmTool(String name, String description, Map<String, Object> parameters) {

    public LlmTool {
        Objects.requireNonNull(name, "name");
        description = description == null ? "" : description;
        parameters = Map.copyOf(Objects.requireNonNull(parameters, "parameters"));
    }
}
