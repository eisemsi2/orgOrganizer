package com.orgask.orchestration.agents;

import java.util.Map;
import java.util.Objects;

/**
 * A tool as a server lists it (ADR-0025): its name, description and JSON Schema for the arguments. Comes from the
 * server, so it is untrusted: the policy decides what the model sees.
 */
public record ToolSpec(String name, String description, Map<String, Object> inputSchema) {

    public ToolSpec {
        Objects.requireNonNull(name, "name");
        description = description == null ? "" : description;
        inputSchema = Map.copyOf(Objects.requireNonNull(inputSchema, "inputSchema"));
    }
}
