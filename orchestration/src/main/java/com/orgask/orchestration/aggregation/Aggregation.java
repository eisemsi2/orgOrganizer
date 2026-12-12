package com.orgask.orchestration.aggregation;

import com.orgask.llm.TokenUsage;
import java.util.Objects;
import java.util.Optional;

/**
 * An aggregated answer and how it was made (ADR-0021).
 *
 * @param aggregator {@code llm} when the model's merged claims were used, otherwise {@code rules}
 * @param fallback   why the model's answer was not used, when one was asked for
 * @param model      the model asked, if any (also when its answer was rejected: its tokens were spent)
 * @param usage      that call's token usage
 */
public record Aggregation(AggregatedAnswer answer, String aggregator, Optional<String> fallback,
        Optional<String> model, Optional<TokenUsage> usage) {

    public Aggregation {
        Objects.requireNonNull(answer, "answer");
        Objects.requireNonNull(aggregator, "aggregator");
        Objects.requireNonNull(fallback, "fallback");
        Objects.requireNonNull(model, "model");
        Objects.requireNonNull(usage, "usage");
    }

    /** Made by rules, without asking a model. */
    public static Aggregation byRules(AggregatedAnswer answer) {
        return new Aggregation(answer, "rules", Optional.empty(), Optional.empty(), Optional.empty());
    }
}
