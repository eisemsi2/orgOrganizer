package com.orgask.llm;

/**
 * Tokens a call consumed, as the provider reported them (0 when not reported).
 *
 * @param reasoningTokens the part of {@code outputTokens} spent on hidden reasoning
 */
public record TokenUsage(long inputTokens, long outputTokens, long reasoningTokens) {

    public static final TokenUsage NONE = new TokenUsage(0, 0, 0);
}
