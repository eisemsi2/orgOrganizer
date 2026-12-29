package com.orgask.orchestration.charters;

import com.orgask.llm.TokenUsage;

/** What a review took from the model provider. */
public record Usage(int calls, TokenUsage tokens) {}
