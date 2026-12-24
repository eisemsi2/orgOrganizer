package com.orgask.orchestration.workflow;

import com.orgask.orchestration.hold.HoldDecision;
import com.orgask.orchestration.hold.ClaimChoice;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * A reviewer's decision on a held answer, as the {@code decide} signal carries it (ADR-0022 §3). A flat record,
 * because Temporal's JSON can't tell the cases of the sealed {@link HoldDecision} apart.
 *
 * @param decision {@code approve}, {@code rewrite} or {@code per_claim}, as in {@code holds.decision}
 * @param text     the reviewer's statement for {@code rewrite}; null otherwise
 * @param claims   for {@code per_claim} (ADR-0025 §4), an action per held claim; empty otherwise. Signals sent before
 *                 this field existed have none.
 */
public record ReviewDecision(UUID requestId, UUID userId, String decision, String text, List<ClaimDecision> claims) {

    public static final String APPROVE = "approve";
    public static final String REWRITE = "rewrite";
    public static final String PER_CLAIM = "per_claim";

    /** One claim's action as the signal carries it: {@code approve}, {@code rewrite} (with text) or {@code withhold}. */
    public record ClaimDecision(UUID claimId, String action, String text) {}

    public ReviewDecision {
        claims = claims == null ? List.of() : List.copyOf(claims);
    }

    public ReviewDecision(UUID requestId, UUID userId, String decision, String text) {
        this(requestId, userId, decision, text, List.of());
    }

    /**
     * The decision for {@code HoldMachine}, or empty if the signal is malformed. The service validates before
     * signalling, so empty means a bug or a forged signal: the workflow ignores it rather than failing on it.
     */
    Optional<HoldDecision> toHoldDecision() {
        try {
            return switch (decision) {
                case APPROVE -> Optional.of(new HoldDecision.Approve(userId));
                case REWRITE -> Optional.of(new HoldDecision.Rewrite(userId, text));
                case PER_CLAIM -> perClaim();
                case null, default -> Optional.empty();
            };
        } catch (IllegalArgumentException | NullPointerException e) {
            return Optional.empty();
        }
    }

    private Optional<HoldDecision> perClaim() {
        Map<UUID, ClaimChoice> choices = new HashMap<>();
        for (ClaimDecision claim : claims) {
            ClaimChoice choice = switch (claim.action()) {
                case "approve" -> ClaimChoice.approve();
                case "rewrite" -> ClaimChoice.rewrite(claim.text());
                case "withhold" -> ClaimChoice.withhold();
                case null, default -> null;
            };
            if (choice == null || claim.claimId() == null || choices.put(claim.claimId(), choice) != null) {
                return Optional.empty();   // unknown action, no claim, or two actions for one claim
            }
        }
        return Optional.of(new HoldDecision.PerClaim(userId, choices));
    }
}
