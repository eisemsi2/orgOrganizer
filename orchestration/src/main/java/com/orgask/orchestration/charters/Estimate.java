package com.orgask.orchestration.charters;

import com.orgask.llm.TokenUsage;
import java.util.List;
import java.util.Optional;

/**
 * What a review will roughly take, worked out without a model.
 *
 * @param mostCalls           the review stops there
 * @param callsPerSuggestion  what testing one suggested change adds
 * @param tokensPerSuggestion the same in tokens
 * @param edits               what comparing edits by hand adds, if there are any
 */
public record Estimate(int positions, int questions, int calls, int mostCalls, TokenUsage tokens, int callsPerSuggestion,
        TokenUsage tokensPerSuggestion, Optional<ForEdits> edits) {

    /** @param titles the edited positions, in the order of the org */
    public record ForEdits(List<String> titles, int calls, TokenUsage tokens) {}

    /** Where a review with suggestions stops. */
    public int mostCallsWithSuggestions() {
        return mostCalls + 3 * Suggester.MOST * callsPerSuggestion + 3 * edits.map(ForEdits::calls).orElse(0);
    }
}
