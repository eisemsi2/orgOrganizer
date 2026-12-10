package com.orgask.orchestration.agents;

import com.orgask.orchestration.ClaimDraft;
import java.math.BigDecimal;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * An agent's answer. A declined answer carries the reason in {@code text}.
 *
 * @param confidence between 0 and 1, if the agent reports one
 */
public record AgentAnswer(boolean declined, String text, Optional<BigDecimal> confidence, Optional<String> model,
        List<ClaimDraft> claims) {

    public AgentAnswer {
        Objects.requireNonNull(text, "text");
        Objects.requireNonNull(confidence, "confidence");
        Objects.requireNonNull(model, "model");
        claims = List.copyOf(claims);
    }

    public static AgentAnswer declined(String reason) {
        return new AgentAnswer(true, reason, Optional.empty(), Optional.empty(), List.of());
    }
}
