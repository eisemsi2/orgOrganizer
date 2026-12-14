package com.orgask.orchestration.workflow;

import static org.assertj.core.api.Assertions.assertThat;

import com.orgask.orchestration.hold.HoldDecision;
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
}
