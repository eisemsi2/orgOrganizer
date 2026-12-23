package com.orgask.orchestration.agents;

import com.orgask.llm.TokenUsage;
import com.orgask.orchestration.ClaimDraft;
import com.orgask.orchestration.Gap;
import java.math.BigDecimal;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * An agent's answer. A declined answer carries the reason in {@code text}.
 *
 * @param confidence between 0 and 1, if the agent reports one
 * @param usage      tokens the answer cost, recorded on the response (FR-B6 cost, open question Q14)
 * @param gaps       the parts of the question its charter doesn't cover (ADR-0024); none when declined
 * @param toolCalls  every tool call made or refused for this answer, in order (ADR-0025 §3); kept even when declined
 */
public record AgentAnswer(boolean declined, String text, Optional<BigDecimal> confidence, Optional<String> model,
        List<ClaimDraft> claims, TokenUsage usage, List<Gap> gaps, List<ToolCallRecord> toolCalls) {

    public AgentAnswer {
        Objects.requireNonNull(text, "text");
        Objects.requireNonNull(confidence, "confidence");
        Objects.requireNonNull(model, "model");
        claims = List.copyOf(claims);
        Objects.requireNonNull(usage, "usage");
        gaps = List.copyOf(gaps);
        toolCalls = List.copyOf(toolCalls);
        if (declined && !gaps.isEmpty()) {
            throw new IllegalArgumentException("a declined answer has no gaps: the whole question is the gap");
        }
    }

    /** An answer that used no tools. */
    public AgentAnswer(boolean declined, String text, Optional<BigDecimal> confidence, Optional<String> model,
            List<ClaimDraft> claims, TokenUsage usage, List<Gap> gaps) {
        this(declined, text, confidence, model, claims, usage, gaps, List.of());
    }

    public static AgentAnswer declined(String reason) {
        return new AgentAnswer(true, reason, Optional.empty(), Optional.empty(), List.of(), TokenUsage.NONE, List.of());
    }

    /** The response's kind: {@code declined}, {@code partial} when something isn't covered, else {@code answer}. */
    public String kind() {
        return declined ? "declined" : gaps.isEmpty() ? "answer" : "partial";
    }
}
