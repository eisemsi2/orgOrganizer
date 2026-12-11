package com.orgask.orchestration.models;

import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * One of a tenant's LLM providers ({@code llm_providers} row). Holds the secret's reference, never the secret.
 *
 * @param apiStyle     {@code openai_compatible}, {@code anthropic} or {@code other}; only the first is supported yet
 * @param routerModel  set on at most one provider per tenant: the model the LLM router uses
 */
public record ProviderConfig(UUID id, String name, String apiStyle, Optional<String> baseUrl, String secretRef,
        Optional<String> defaultModel, Optional<String> routerModel) {

    public static final String OPENAI_COMPATIBLE = "openai_compatible";

    public ProviderConfig {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(name, "name");
        Objects.requireNonNull(apiStyle, "apiStyle");
        Objects.requireNonNull(baseUrl, "baseUrl");
        Objects.requireNonNull(secretRef, "secretRef");
        Objects.requireNonNull(defaultModel, "defaultModel");
        Objects.requireNonNull(routerModel, "routerModel");
    }
}
