package com.orgask.orchestration.workflow;

import static org.assertj.core.api.Assertions.assertThat;

import com.orgask.orchestration.hold.HoldDecision;
import com.orgask.orchestration.hold.ClaimChoice;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** A malformed signal must never fail the workflow: it becomes "no decision", and the hold stays open. */
class ReviewDecisionTest {

    private static final UUID ID = UUID.fromString("00000000-0000-7000-8000-000000000001");

    @Test
    void approveAndRewriteBecomeHoldDecisions() {
        assertThat(new ReviewDecision(ID, ID, "approve", null).toHoldDecision())
                .contains(new HoldDecision.Approve(ID));
        assertThat(new ReviewDecision(ID, ID, "rewrite", "Settled.").toHoldDecision())
                .contains(new HoldDecision.Rewrite(ID, "Settled."));
    }

    @Test
    void aMalformedDecisionIsNoDecision() {
        assertThat(new ReviewDecision(ID, ID, "rewrite", " ").toHoldDecision()).isEmpty();
        assertThat(new ReviewDecision(ID, ID, "rewrite", null).toHoldDecision()).isEmpty();
        assertThat(new ReviewDecision(ID, ID, "rewrite", "x".repeat(3001)).toHoldDecision()).isEmpty();
        assertThat(new ReviewDecision(ID, null, "approve", null).toHoldDecision()).isEmpty();
        assertThat(new ReviewDecision(ID, ID, "ignore", null).toHoldDecision()).isEmpty();
        assertThat(new ReviewDecision(ID, ID, null, null).toHoldDecision()).isEmpty();
    }

    @Test
    void aPerClaimDecisionCarriesAnActionForEachClaim() {
        UUID claim = UUID.fromString("00000000-0000-7000-8000-000000000c01");
        UUID other = UUID.fromString("00000000-0000-7000-8000-000000000c02");
        ReviewDecision signal = new ReviewDecision(ID, ID, "per_claim", null, List.of(
                new ReviewDecision.ClaimDecision(claim, "rewrite", "Not ready."),
                new ReviewDecision.ClaimDecision(other, "withhold", null)));

        assertThat(signal.toHoldDecision()).contains(new HoldDecision.PerClaim(ID, Map.of(
                claim, ClaimChoice.rewrite("Not ready."), other, ClaimChoice.withhold())));
    }

    @Test
    void aMalformedPerClaimDecisionIsNoDecision() {
        UUID claim = UUID.fromString("00000000-0000-7000-8000-000000000c01");
        assertThat(new ReviewDecision(ID, ID, "per_claim", null, List.of()).toHoldDecision()).isEmpty();
        assertThat(new ReviewDecision(ID, ID, "per_claim", null,
                List.of(new ReviewDecision.ClaimDecision(claim, "publish", null))).toHoldDecision()).isEmpty();
        assertThat(new ReviewDecision(ID, ID, "per_claim", null,
                List.of(new ReviewDecision.ClaimDecision(claim, "rewrite", " "))).toHoldDecision()).isEmpty();
        assertThat(new ReviewDecision(ID, ID, "per_claim", null, List.of(
                new ReviewDecision.ClaimDecision(claim, "approve", null),
                new ReviewDecision.ClaimDecision(claim, "withhold", null)))).as("one action per claim")
                .extracting(ReviewDecision::toHoldDecision).isEqualTo(java.util.Optional.empty());
        assertThat(new ReviewDecision(ID, ID, "approve", null).claims()).as("old signals have none").isEmpty();
    }
}
