package com.orgask.orchestration.charters;

import com.orgask.llm.TokenUsage;

/**
 * What a review will roughly take, worked out without a model.
 *
 * @param mostCalls the review stops there
 */
public record Estimate(int positions, int questions, int calls, int mostCalls, TokenUsage tokens) {}
