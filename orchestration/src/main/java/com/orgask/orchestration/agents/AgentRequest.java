package com.orgask.orchestration.agents;

import com.orgask.orchestration.models.ProviderConfig;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * A question for a node's agent, with the context it may use.
 *
 * @param model    the binding's model; empty means the provider's default model
 * @param provider the binding's LLM provider; empty if the binding has none
 * @param tools    the tool servers the agent may use, with its holder's credentials (ADR-0025); empty: charter only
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
        String question,
        List<ToolAccess> tools) {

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
        tools = List.copyOf(tools);
    }

    /** A request without tools: the agent answers from its charter only. */
    public AgentRequest(UUID tenantId, UUID caseId, UUID taskId, UUID nodeId, String nodeTitle,
            Optional<String> charterSummary, Optional<String> model, Optional<ProviderConfig> provider, String question) {
        this(tenantId, caseId, taskId, nodeId, nodeTitle, charterSummary, model, provider, question, List.of());
    }
}
