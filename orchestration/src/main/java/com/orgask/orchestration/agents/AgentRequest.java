package com.orgask.orchestration.agents;

import com.orgask.orchestration.models.ProviderConfig;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * A question for a node's agent, with the context it may use.
 *
 * @param model    the binding's model; empty means the provider's default model
 * @param provider the binding's LLM provider; empty if the binding has none
 */
public record AgentRequest(
        UUID tenantId,
        UUID caseId,
        UUID taskId,
        UUID nodeId,
        String nodeTitle,
        Optional<String> charterSummary,
        Optional<String> model,
        Optional<ProviderConfig> provider,
        String question) {

    public AgentRequest {
        Objects.requireNonNull(tenantId, "tenantId");
        Objects.requireNonNull(caseId, "caseId");
        Objects.requireNonNull(taskId, "taskId");
        Objects.requireNonNull(nodeId, "nodeId");
        Objects.requireNonNull(nodeTitle, "nodeTitle");
        Objects.requireNonNull(charterSummary, "charterSummary");
        Objects.requireNonNull(model, "model");
        Objects.requireNonNull(provider, "provider");
        Objects.requireNonNull(question, "question");
    }
}
