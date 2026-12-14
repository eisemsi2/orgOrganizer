package com.orgask.orchestration;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * The hold policy that applies to a node, or the tenant default, and where it comes from.
 *
 * @param source    {@code node} (its own), {@code tenant} (the tenant default) or {@code built_in} (neither is set)
 * @param reserve   ISO-8601 duration, e.g. {@code PT4H}
 * @param updatedBy who set it; null for {@code built_in}
 */
public record HoldPolicyView(String source, List<String> holdWhen, String onTimeout, String reserve, UUID updatedBy,
        Instant updatedAt) {

    public HoldPolicyView {
        holdWhen = List.copyOf(holdWhen);
    }
}
