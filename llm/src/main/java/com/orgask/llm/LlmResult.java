package com.orgask.llm;

import java.util.Map;
import java.util.Objects;

/**
 * A model's answer.
 *
 * @param json  the answer parsed as a JSON object: values are {@code String}, {@code Boolean}, {@code Number},
 *              {@code List}, {@code Map} or {@code null}. Untrusted: validate before acting on it.
 * @param model the model id the provider says answered
 */
public record LlmResult(Map<String, Object> json, String model, TokenUsage usage) {

    public LlmResult {
        Objects.requireNonNull(json, "json");
        Objects.requireNonNull(model, "model");
        Objects.requireNonNull(usage, "usage");
    }
}
