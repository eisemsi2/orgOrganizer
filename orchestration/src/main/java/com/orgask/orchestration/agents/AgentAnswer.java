package com.orgask.orchestration.agents;

import com.orgask.llm.TokenUsage;
import com.orgask.orchestration.ClaimDraft;
import com.orgask.orchestration.Gap;
import java.math.BigDecimal;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * An agent's answer. A declined answer carries the reason in {@code text}.
 *
 * @param confidence between 0 and 1, if the agent reports one
 * @param usage      tokens the answer cost, recorded on the response (FR-B6 cost, open question Q14)
 * @param gaps       the parts of the question its charter doesn't cover (ADR-0024); none when declined
 * @param toolCalls  every tool call made or refused for this answer, in order (ADR-0025 §3); kept even when declined
 * @param evidence   the quotes the claims cite, checked against the calls' outputs; shown only in the review
 * @param summaries  the agent's suggested safe versions of tool-based claims (ADR-0025 §8b); shown only in the review
 */
public record AgentAnswer(boolean declined, String text, Optional<BigDecimal> confidence, Optional<String> model,
        List<ClaimDraft> claims, TokenUsage usage, List<Gap> gaps, List<ToolCallRecord> toolCalls,
        List<Evidence> evidence, List<Summary> summaries) {

    /**
     * One quote a claim cites (ADR-0025 §3), stored in {@code claim_evidence}.
     *
     * @param claimIndex the claim's index in {@link #claims()}
     * @param quote      whitespace-normalised, as checked
     */
    public record Evidence(int claimIndex, UUID toolCallId, String quote) {
        public Evidence {
            Objects.requireNonNull(toolCallId, "toolCallId");
            Objects.requireNonNull(quote, "quote");
        }
    }

    /**
     * A suggested safe version of a tool-based claim (ADR-0025 §8b), stored in {@code claims.safe_summary}: at most
     * {@link #MAX_TEXT} characters, and quoting none of the claim's evidence.
     *
     * @param claimIndex the claim's index in {@link #claims()}
     */
    public record Summary(int claimIndex, String text) {

        public static final int MAX_TEXT = 300;

        public Summary {
            Objects.requireNonNull(text, "text");
            if (text.isBlank() || text.length() > MAX_TEXT) {
                throw new IllegalArgumentException("a summary has 1 to " + MAX_TEXT + " characters");
            }
        }
    }

    /** An answer whose claims carry no suggested summaries. */
    public AgentAnswer(boolean declined, String text, Optional<BigDecimal> confidence, Optional<String> model,
            List<ClaimDraft> claims, TokenUsage usage, List<Gap> gaps, List<ToolCallRecord> toolCalls,
            List<Evidence> evidence) {
        this(declined, text, confidence, model, claims, usage, gaps, toolCalls, evidence, List.of());
    }

    public AgentAnswer {
        Objects.requireNonNull(text, "text");
        Objects.requireNonNull(confidence, "confidence");
        Objects.requireNonNull(model, "model");
        claims = List.copyOf(claims);
        Objects.requireNonNull(usage, "usage");
        gaps = List.copyOf(gaps);
        toolCalls = List.copyOf(toolCalls);
        evidence = List.copyOf(evidence);
        summaries = List.copyOf(summaries);
        if (declined && !gaps.isEmpty()) {
            throw new IllegalArgumentException("a declined answer has no gaps: the whole question is the gap");
        }
    }

    /** An answer that used no tools. */
    public AgentAnswer(boolean declined, String text, Optional<BigDecimal> confidence, Optional<String> model,
            List<ClaimDraft> claims, TokenUsage usage, List<Gap> gaps) {
        this(declined, text, confidence, model, claims, usage, gaps, List.of(), List.of());
    }

    public static AgentAnswer declined(String reason) {
        return new AgentAnswer(true, reason, Optional.empty(), Optional.empty(), List.of(), TokenUsage.NONE, List.of());
    }

    /** Whether any tool call returned data: then nothing the agent wrote goes up without its holder (Q18). */
    public boolean readToolData() {
        return toolCalls.stream().anyMatch(ToolCallRecord::returnedData);
    }

    /** The response's kind: {@code declined}, {@code partial} when something isn't covered, else {@code answer}. */
    public String kind() {
        return declined ? "declined" : gaps.isEmpty() ? "answer" : "partial";
    }
}
