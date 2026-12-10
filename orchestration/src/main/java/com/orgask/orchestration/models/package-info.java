/**
 * Which model a tenant uses for what (ADR-0019): provider configuration from {@code llm_providers} and the
 * {@link com.orgask.llm.LlmClient} for it. Plain Java, no Temporal: callers read configuration inside a tenant
 * transaction, then call the model outside it.
 */
package com.orgask.orchestration.models;
