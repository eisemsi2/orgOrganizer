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
 * @param reasoningEffort the agent's reasoning effort as sent on the wire ({@code low}, {@code high}, …); empty means
 *                      the default: low from the charter alone, medium with tools (#30)
 */
public record NodeBinding(BindingKind kind, int autonomyLevel, Optional<Duration> sla, Optional<UUID> llmProviderId,
        Optional<String> model, Optional<String> reasoningEffort) {

    public NodeBinding {
        Objects.requireNonNull(kind, "kind");
        Objects.requireNonNull(sla, "sla");
        Objects.requireNonNull(llmProviderId, "llmProviderId");
        Objects.requireNonNull(model, "model");
        Objects.requireNonNull(reasoningEffort, "reasoningEffort");
    }

    /** A binding with the default reasoning effort. */
    public NodeBinding(BindingKind kind, int autonomyLevel, Optional<Duration> sla, Optional<UUID> llmProviderId,
            Optional<String> model) {
        this(kind, autonomyLevel, sla, llmProviderId, model, Optional.empty());
    }

    public static NodeBinding human() {
        return new NodeBinding(BindingKind.HUMAN, 0, Optional.empty(), Optional.empty(), Optional.empty());
    }
}
