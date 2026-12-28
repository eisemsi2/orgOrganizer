package com.orgask.orchestration.hold;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.orgask.graph.BindingKind;
import java.time.Duration;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;

class HoldPolicyTest {

    private static final long HOUR = 3_600_000;

    @Test
    void theDefaultPolicyHoldsAConflictedAnswerAndReleasesItMarkedOnTimeout() {
        Optional<Hold> hold = HoldPolicy.DEFAULT.check(HoldFixtures.conflicted());

        assertThat(hold).hasValueSatisfying(h -> {
            assertThat(h.triggered()).containsExactly(HoldCondition.CONFLICT);
            assertThat(h.heldClaims()).containsExactlyInAnyOrder(0, 1, 3);
            assertThat(h.onTimeout()).isEqualTo(TimeoutAction.RELEASE_MARKED);
        });
    }

    @Test
    void anAnswerNoConditionMatchesIsNotHeld() {
        assertThat(HoldPolicy.DEFAULT.check(HoldFixtures.calm())).isEmpty();
    }

    @Test
    void aPolicyWithoutConditionsNeverHolds() {
        HoldPolicy never = new HoldPolicy(Set.of(), Optional.empty(), Duration.ofHours(4));

        assertThat(never.check(HoldFixtures.conflicted())).isEmpty();
    }

    @Test
    void thePolicysTimeoutActionReplacesTheConditionsDefault() {
        HoldPolicy strict = new HoldPolicy(Set.of(HoldCondition.CONFLICT), Optional.of(TimeoutAction.WITHHOLD_ALL),
                Duration.ofHours(4));

        assertThat(strict.check(HoldFixtures.conflicted()).orElseThrow().onTimeout())
                .isEqualTo(TimeoutAction.WITHHOLD_ALL);
    }

    @Test
    void aNodeThatCantHoldReservesNothing() {
        assertThat(HoldPolicy.DEFAULT.reserveMillis(false, 72 * HOUR)).isZero();
    }

    @Test
    void aPolicyThatNeverHoldsReservesNothing() {
        HoldPolicy never = new HoldPolicy(Set.of(), Optional.empty(), Duration.ofHours(4));

        assertThat(never.reserveMillis(true, 72 * HOUR)).isZero();
    }

    @Test
    void aLongCaseReservesTheWholeReserve() {
        assertThat(HoldPolicy.DEFAULT.reserveMillis(true, 72 * HOUR)).isEqualTo(4 * HOUR);
    }

    @Test
    void aShortCaseReservesAtMostAQuarterOfTheRemainingTime() {
        assertThat(HoldPolicy.DEFAULT.reserveMillis(true, HOUR)).isEqualTo(HOUR / 4);
        assertThat(HoldPolicy.DEFAULT.reserveMillis(true, 0)).isZero();
    }

    @Test
    void negativeRemainingTimeIsRefused() {
        assertThatThrownBy(() -> HoldPolicy.DEFAULT.reserveMillis(true, -1))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void reservesOutsideOneMinuteToThirtyDaysAreRefused() {
        assertThatThrownBy(() -> new HoldPolicy(Set.of(), Optional.empty(), Duration.ofSeconds(59)))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new HoldPolicy(Set.of(), Optional.empty(), Duration.ofDays(31)))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void onlyAHumanOrHybridNodeWithAHolderBelowTheOriginCanHold() {
        assertThat(HoldPolicy.nodeCanHold(BindingKind.HUMAN, true, false, false)).isTrue();
        assertThat(HoldPolicy.nodeCanHold(BindingKind.HYBRID, true, false, false)).isTrue();
    }

    @Test
    void theOriginAVacantNodeAndNodesWithoutAPersonNeverHold() {
        assertThat(HoldPolicy.nodeCanHold(BindingKind.HUMAN, true, false, true)).as("origin").isFalse();
        assertThat(HoldPolicy.nodeCanHold(BindingKind.HUMAN, false, false, false)).as("nobody holds it").isFalse();
        assertThat(HoldPolicy.nodeCanHold(BindingKind.HUMAN, true, true, false))
                .as("held by the asker, who sees the conflict in their answer (#28)").isFalse();
        assertThat(HoldPolicy.nodeCanHold(BindingKind.HYBRID, true, true, false)).as("hybrid, held by the asker").isFalse();
        for (BindingKind kind : new BindingKind[] {BindingKind.AGENT, BindingKind.VACANT, BindingKind.INTEGRATION,
                BindingKind.EXTERNAL_AGENT}) {
            assertThat(HoldPolicy.nodeCanHold(kind, true, false, false)).as(kind.name()).isFalse();
        }
    }
}
