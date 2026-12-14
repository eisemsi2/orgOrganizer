package com.orgask.orchestration;

/**
 * How long cases asked without a timeout run (FR-B6, ADR-0022 §6).
 *
 * @param timeout ISO-8601 duration, e.g. {@code PT168H}
 * @param source  {@code tenant} (set by an admin) or {@code built_in} (3 days)
 */
public record CaseTimeoutView(String timeout, String source) {}
