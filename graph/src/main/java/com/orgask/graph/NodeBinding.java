package com.orgask.graph;

import java.time.Duration;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * How a node answers. A node without a {@code node_bindings} row is treated as {@link #human()}.
 *
 * @param sla           how long a human at this node has to answer before escalation; empty means the case default
 * @param llmProviderId the tenant's LLM provider for this node's agent (required for agent and hybrid bindings)
 * @param model         the model id; empty means the provider's default model
 */
public record NodeBinding(BindingKind kind, int autonomyLevel, Optional<Duration> sla, Optional<UUID> llmProviderId,
        Optional<String> model) {

    public NodeBinding {
        Objects.requireNonNull(kind, "kind");
        Objects.requireNonNull(sla, "sla");
        Objects.requireNonNull(llmProviderId, "llmProviderId");
        Objects.requireNonNull(model, "model");
    }

    public static NodeBinding human() {
        return new NodeBinding(BindingKind.HUMAN, 0, Optional.empty(), Optional.empty(), Optional.empty());
    }
}
