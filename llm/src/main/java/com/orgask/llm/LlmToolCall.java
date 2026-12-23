package com.orgask.llm;

import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * A tool call the model asked for. Untrusted: check it before running anything.
 *
 * @param rawArguments the arguments exactly as the model wrote them, sent back with the call in later rounds
 * @param arguments    the arguments parsed as a JSON object; empty if they aren't one
 */
public record LlmToolCall(String id, String name, String rawArguments, Optional<Map<String, Object>> arguments) {

    public LlmToolCall {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(name, "name");
        Objects.requireNonNull(rawArguments, "rawArguments");
        Objects.requireNonNull(arguments, "arguments");
    }
}
