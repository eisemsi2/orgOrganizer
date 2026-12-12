package com.orgask.llm;

import java.util.LinkedHashMap;
import java.util.List;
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

    /** An object schema in strict form: every property required, no others allowed. */
    public static Map<String, Object> strictObject(Map<String, Object> properties) {
        Map<String, Object> schema = new LinkedHashMap<>();
        schema.put("type", "object");
        schema.put("properties", properties);
        schema.put("required", List.copyOf(properties.keySet()));
        schema.put("additionalProperties", false);
        return schema;
    }
}
