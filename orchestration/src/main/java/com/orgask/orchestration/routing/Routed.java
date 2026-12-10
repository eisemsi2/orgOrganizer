package com.orgask.orchestration.routing;

import com.orgask.llm.TokenUsage;
import java.util.Objects;
import java.util.Optional;

/**
 * A routing decision and who made it, stored with the task for the audit trail (NFR-14).
 *
 * @param router which router decided: {@link #RULE_BASED} or {@link #LLM}
 * @param model  the model that chose, when an LLM did
 * @param usage  tokens the decision cost ({@link TokenUsage#NONE} for rules)
 */
public record Routed(RoutingDecision decision, String router, Optional<String> model, TokenUsage usage) {

    public static final String RULE_BASED = "rule-based-v0";
    public static final String LLM = "llm";

    public Routed {
        Objects.requireNonNull(decision, "decision");
        Objects.requireNonNull(router, "router");
        Objects.requireNonNull(model, "model");
        Objects.requireNonNull(usage, "usage");
    }

    public static Routed byRules(RoutingDecision decision) {
        return new Routed(decision, RULE_BASED, Optional.empty(), TokenUsage.NONE);
    }
}
