package com.orgask.orchestration.workflow;

import io.temporal.common.RetryOptions;
import java.time.Duration;

final class Retries {

    /** Database and SpiceDB hiccups: retry with backoff for about 10 minutes, then fail the activity. */
    static final RetryOptions DEFAULT = RetryOptions.newBuilder()
            .setInitialInterval(Duration.ofSeconds(1))
            .setBackoffCoefficient(2.0)
            .setMaximumInterval(Duration.ofMinutes(1))
            .setMaximumAttempts(15)
            .setDoNotRetry(IllegalArgumentException.class.getName(), IllegalStateException.class.getName())
            .build();

    private Retries() {}
}
