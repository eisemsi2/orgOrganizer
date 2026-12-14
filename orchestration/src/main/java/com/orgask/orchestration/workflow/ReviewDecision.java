package com.orgask.orchestration.workflow;

import com.orgask.orchestration.hold.HoldDecision;
import java.util.Optional;
import java.util.UUID;

/**
 * A reviewer's decision on a held answer, as the {@code decide} signal carries it (ADR-0022 §3). A flat record,
 * because Temporal's JSON can't tell the cases of the sealed {@link HoldDecision} apart.
 *
 * @param decision {@code approve} or {@code rewrite}, as in {@code holds.decision}
 * @param text     the reviewer's statement for {@code rewrite}; null for {@code approve}
 */
public record ReviewDecision(UUID requestId, UUID userId, String decision, String text) {

    public static final String APPROVE = "approve";
    public static final String REWRITE = "rewrite";

    /**
     * The decision for {@code HoldMachine}, or empty if the signal is malformed. The service validates before
     * signalling, so empty means a bug or a forged signal: the workflow ignores it rather than failing on it.
     */
    Optional<HoldDecision> toHoldDecision() {
        try {
            return switch (decision) {
                case APPROVE -> Optional.of(new HoldDecision.Approve(userId));
                case REWRITE -> Optional.of(new HoldDecision.Rewrite(userId, text));
                case null, default -> Optional.empty();
            };
        } catch (IllegalArgumentException | NullPointerException e) {
            return Optional.empty();
        }
    }
}
