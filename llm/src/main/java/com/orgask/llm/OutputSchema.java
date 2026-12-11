package com.orgask.llm;

import java.util.Map;
import java.util.Objects;

/**
 * The JSON Schema the model's answer must match, sent as a strict {@code json_schema} response format. Keep schemas
 * flat: every property required, {@code additionalProperties: false}, no {@code oneOf} or recursion (ADR-0019).
 *
 * @param name   identifier for the schema, e.g. {@code "routing_decision"}
 * @param schema the JSON Schema as nested maps, lists, strings, numbers and booleans
 */
public record OutputSchema(String name, Map<String, Object> schema) {

    public OutputSchema {
        Objects.requireNonNull(name, "name");
        schema = Map.copyOf(schema);
    }
}
