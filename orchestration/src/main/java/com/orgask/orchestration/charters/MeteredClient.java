package com.orgask.orchestration.charters;

import com.orgask.llm.LlmClient;
import com.orgask.llm.LlmException;
import com.orgask.llm.LlmRequest;
import com.orgask.llm.LlmResult;
import com.orgask.llm.TokenUsage;

/**
 * Counts what a review uses and stops it at the limit. A provider that fails stops it too: the router would fall back to
 * asking every report, and that would look like overlapping charters.
 */
final class MeteredClient implements LlmClient {

    private static final int TRIES = 3;

    private final LlmClient client;
    private final int mostCalls;
    private int calls;
    private TokenUsage tokens = TokenUsage.NONE;

    MeteredClient(LlmClient client, int mostCalls) {
        this.client = client;
        this.mostCalls = mostCalls;
    }

    /** One call. An answer that can't be read is the router's to handle, exactly as for a real question. */
    @Override
    public LlmResult complete(LlmRequest request) {
        synchronized (this) {
            if (calls == mostCalls) {
                throw new ReviewStopped("Stopped at the limit of %d calls to the model.".formatted(mostCalls));
            }
            calls++;
        }
        try {
            LlmResult result = client.complete(request);
            synchronized (this) {
                tokens = tokens.plus(result.usage());
            }
            return result;
        } catch (LlmException e) {
            if (e.kind() == LlmException.Kind.INVALID_OUTPUT) {
                throw e;
            }
            throw new ReviewStopped("The model provider can't be used: " + e.getMessage());
        }
    }

    /** For the review's own requests: asks again when the answer can't be read. */
    LlmResult ask(LlmRequest request) {
        for (int attempt = 1; ; attempt++) {
            try {
                return complete(request);
            } catch (LlmException e) {
                if (attempt == TRIES) {
                    throw new ReviewStopped("The model gave no usable answer, %d times in a row: %s".formatted(TRIES, e.getMessage()));
                }
            }
        }
    }

    synchronized Usage used() {
        return new Usage(calls, tokens);
    }
}
