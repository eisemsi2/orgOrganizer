package com.orgask.app;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * How OrgAsk calls the tenants' LLM providers (ADR-0019). Which provider and model is configuration per tenant
 * ({@code llm_providers}, {@code node_bindings}); these are the process-wide client settings.
 *
 * @param timeout    for one model call, including reasoning
 * @param maxRetries quick retries of transient failures inside one call; Temporal retries the activity after that
 */
@ConfigurationProperties("orgask.llm")
public record LlmProperties(
        @DefaultValue("90s") Duration timeout,
        @DefaultValue("1") int maxRetries) {}
