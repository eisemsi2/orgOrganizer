package com.orgask.orchestration.charters;

import com.orgask.llm.LlmClient;
import com.orgask.llm.LlmException;
import com.orgask.llm.LlmRequest;
import com.orgask.llm.LlmResult;
import com.orgask.llm.TokenUsage;
import java.time.Duration;
import java.util.function.Consumer;

/**
 * Counts what a review uses, stops at the limit, and slows down for a provider that can't keep up. A provider that fails
 * for good stops the review: the router would fall back to asking every report, and that would look like overlapping
 * charters.
 */
final class MeteredClient implements LlmClient {

    private static final int TRIES = 5;
    private static final int TRIES_FOR_A_USABLE_ANSWER = 3;

    private final LlmClient client;
    private final int mostCalls;
    private final Duration pause;
    private final Consumer<String> progress;
    private int calls;
    private TokenUsage tokens = TokenUsage.NONE;
    private int atOnce;
    private int running;
    /** How often it slowed down. Calls that were on their way before that don't slow it down again. */
    private int slowdowns;

    /**
     * @param atOnce how many calls run at the same time, until the provider has trouble
     * @param pause  before a failed call is tried again; twice as long each time
     */
    MeteredClient(LlmClient client, int mostCalls, int atOnce, Duration pause, Consumer<String> progress) {
        this.client = client;
        this.mostCalls = mostCalls;
        this.atOnce = atOnce;
        this.pause = pause;
        this.progress = progress;
    }

    /**
     * One call, however often it has to be tried. An answer that can't be read is the router's to handle, exactly as for a
     * real question.
     *
     * @throws NoAnswer      at the limit
     * @throws ReviewStopped if the provider can't be used
     */
    @Override
    public LlmResult complete(LlmRequest request) {
        count();
        for (int attempt = 1; ; attempt++) {
            int before = enter();
            LlmException failure;
            try {
                LlmResult result = client.complete(request);
                add(result.usage());
                return result;
            } catch (LlmException e) {
                failure = e;
            } finally {
                leave();
            }
            if (failure.kind() == LlmException.Kind.INVALID_OUTPUT) {
                throw failure;
            }
            if (!failure.retryable() || attempt == TRIES) {
                throw new ReviewStopped("The model provider can't be used: " + failure.getMessage());
            }
            slowDown(before, failure.getMessage());
            sleep(pause.multipliedBy(1L << (attempt - 1)));
        }
    }

    /**
     * For the review's own requests: asks again when the answer can't be read.
     *
     * @throws NoAnswer if it never can, or at the limit
     */
    LlmResult ask(LlmRequest request) {
        for (int attempt = 1; ; attempt++) {
            try {
                return complete(request);
            } catch (LlmException e) {
                if (attempt == TRIES_FOR_A_USABLE_ANSWER) {
                    throw new NoAnswer(e.getMessage(), false);
                }
            }
        }
    }

    synchronized Usage used() {
        return new Usage(calls, tokens);
    }

    private synchronized void count() {
        if (calls == mostCalls) {
            throw new NoAnswer("at the limit", true);
        }
        calls++;
    }

    private synchronized void add(TokenUsage usage) {
        tokens = tokens.plus(usage);
    }

    private synchronized int enter() {
        while (running >= atOnce) {
            try {
                wait();
            } catch (InterruptedException e) {
                throw interrupted();
            }
        }
        running++;
        return slowdowns;
    }

    private synchronized void leave() {
        running--;
        notifyAll();
    }

    private synchronized void slowDown(int before, String why) {
        if (before == slowdowns) {
            slowdowns++;
            atOnce = Math.max(1, atOnce / 2);
            progress.accept("%s. Trying again, with at most %d call%s at once".formatted(why, atOnce, atOnce == 1 ? "" : "s"));
        }
    }

    private static void sleep(Duration time) {
        try {
            Thread.sleep(time);
        } catch (InterruptedException e) {
            throw interrupted();
        }
    }

    private static ReviewStopped interrupted() {
        Thread.currentThread().interrupt();
        return new ReviewStopped("Interrupted.");
    }
}
