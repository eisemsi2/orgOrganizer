package com.orgask.orchestration;

import java.util.UUID;

/**
 * The holder's choice on one held tool claim (ADR-0025 §5).
 *
 * @param action {@code approve}, {@code rewrite} or {@code withhold}
 * @param text   the safe summary for {@code rewrite}; null otherwise
 */
public record ClaimAction(UUID claimId, String action, String text) {}
