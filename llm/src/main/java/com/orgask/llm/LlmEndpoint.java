package com.orgask.llm;

import java.util.Objects;

/**
 * Where and how to reach an OpenAI-compatible API.
 *
 * @param baseUrl e.g. {@code https://api.meta.ai/v1}; {@code /chat/completions} is appended
 */
public record LlmEndpoint(String baseUrl, ApiKey apiKey) {

    public LlmEndpoint {
        Objects.requireNonNull(baseUrl, "baseUrl");
        Objects.requireNonNull(apiKey, "apiKey");
        if (!baseUrl.startsWith("https://") && !baseUrl.startsWith("http://")) {
            throw new IllegalArgumentException("baseUrl must be an http(s) URL");
        }
    }
}
