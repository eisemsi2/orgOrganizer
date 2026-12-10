package com.orgask.orchestration.agents;

import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/** A question for a node's agent, with the context it may use. */
public record AgentRequest(
        UUID tenantId,
        UUID caseId,
        UUID taskId,
        UUID nodeId,
        String nodeTitle,
        Optional<String> charterSummary,
        Optional<String> model,
        String question) {

    public AgentRequest {
        Objects.requireNonNull(tenantId, "tenantId");
        Objects.requireNonNull(caseId, "caseId");
        Objects.requireNonNull(taskId, "taskId");
        Objects.requireNonNull(nodeId, "nodeId");
        Objects.requireNonNull(nodeTitle, "nodeTitle");
        Objects.requireNonNull(charterSummary, "charterSummary");
        Objects.requireNonNull(model, "model");
        Objects.requireNonNull(question, "question");
    }
}
