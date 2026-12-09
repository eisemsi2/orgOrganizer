package com.orgask.orchestration.workflow;

/**
 * Per-case limits (FR-B6). Durations are milliseconds to keep workflow payloads plain JSON.
 *
 * @param maxDepth      how many delegation hops below the origin node
 * @param maxFanOut     how many nodes one task may delegate to
 * @param timeoutMillis wall-clock time until the case answers with whatever it has
 * @param humanSlaMillis default time a person has before a reminder, then escalation (FR-C3)
 */
public record CaseLimits(int maxDepth, int maxFanOut, long timeoutMillis, long humanSlaMillis) {

    public static final int MAX_DEPTH_LIMIT = 8;
    public static final int MAX_FAN_OUT_LIMIT = 25;
    public static final long MIN_DURATION_MILLIS = 60_000;
    public static final long MAX_TIMEOUT_MILLIS = 30L * 24 * 3_600_000;

    public CaseLimits {
        if (maxDepth < 1 || maxDepth > MAX_DEPTH_LIMIT) {
            throw new IllegalArgumentException("maxDepth must be between 1 and " + MAX_DEPTH_LIMIT);
        }
        if (maxFanOut < 1 || maxFanOut > MAX_FAN_OUT_LIMIT) {
            throw new IllegalArgumentException("maxFanOut must be between 1 and " + MAX_FAN_OUT_LIMIT);
        }
        if (timeoutMillis < MIN_DURATION_MILLIS || timeoutMillis > MAX_TIMEOUT_MILLIS) {
            throw new IllegalArgumentException("timeout must be between 1 minute and 30 days");
        }
        if (humanSlaMillis < MIN_DURATION_MILLIS || humanSlaMillis > timeoutMillis) {
            throw new IllegalArgumentException("humanSla must be at least 1 minute and at most the timeout");
        }
    }

    public static CaseLimits defaults() {
        return new CaseLimits(4, 8, 3L * 24 * 3_600_000, 4L * 3_600_000);
    }
}
