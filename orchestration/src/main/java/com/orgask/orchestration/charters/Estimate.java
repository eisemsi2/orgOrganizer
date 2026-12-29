package com.orgask.orchestration.charters;

import com.orgask.llm.TokenUsage;

/**
 * What a review will roughly take, worked out without a model.
 *
 * @param mostCalls           the review stops there
 * @param callsPerSuggestion  what testing one suggested change adds
 * @param tokensPerSuggestion the same in tokens
 */
public record Estimate(int positions, int questions, int calls, int mostCalls, TokenUsage tokens, int callsPerSuggestion,
        TokenUsage tokensPerSuggestion) {

    /** Where a review with suggestions stops. */
    public int mostCallsWithSuggestions() {
        return mostCalls + 3 * Suggester.MOST * callsPerSuggestion;
    }
}
