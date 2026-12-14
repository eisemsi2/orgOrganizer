package com.orgask.orchestration.hold;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.orgask.orchestration.hold.HoldMachine.Transition;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class HoldMachineTest {

    private static final UUID REVIEWER = UUID.randomUUID();
    private static final HoldDecision APPROVE = new HoldDecision.Approve(REVIEWER);

    private final HoldMachine machine = new HoldMachine(TimeoutAction.RELEASE_MARKED);

    @Test
    void startingAHoldNotifiesTheReviewer() {
        assertThat(machine.next(HoldState.HELD, new HoldEvent.Started())).isEqualTo(
                new Transition(HoldState.AWAITING_REVIEW, List.of(new HoldEffect.NotifyReviewer())));
    }

    @Test
    void aMissedSlaEscalatesAndKeepsEscalating() {
        Transition first = machine.next(HoldState.AWAITING_REVIEW, new HoldEvent.SlaElapsed());
        Transition second = machine.next(first.state(), new HoldEvent.SlaElapsed());

        assertThat(first).isEqualTo(new Transition(HoldState.ESCALATED, List.of(new HoldEffect.Escalate())));
        assertThat(second).isEqualTo(new Transition(HoldState.ESCALATED, List.of(new HoldEffect.Escalate())));
    }

    @Test
    void aDecisionResolvesTheHoldBeforeOrAfterEscalation() {
        HoldDecision rewrite = new HoldDecision.Rewrite(REVIEWER, "QA is right: two blockers are open.");

        assertThat(machine.next(HoldState.AWAITING_REVIEW, new HoldEvent.Decided(APPROVE))).isEqualTo(
                new Transition(HoldState.RESOLVED, List.of(new HoldEffect.RecordDecision(APPROVE))));
        assertThat(machine.next(HoldState.ESCALATED, new HoldEvent.Decided(rewrite))).isEqualTo(
                new Transition(HoldState.RESOLVED, List.of(new HoldEffect.RecordDecision(rewrite))));
    }

    @Test
    void theWindowClosingReleasesWithTheHoldsTimeoutAction() {
        HoldMachine strict = new HoldMachine(TimeoutAction.WITHHOLD_HELD);

        assertThat(strict.next(HoldState.AWAITING_REVIEW, new HoldEvent.WindowClosed())).isEqualTo(
                new Transition(HoldState.RELEASED, List.of(new HoldEffect.Release(TimeoutAction.WITHHOLD_HELD))));
        assertThat(strict.next(HoldState.ESCALATED, new HoldEvent.WindowClosed())).isEqualTo(
                new Transition(HoldState.RELEASED, List.of(new HoldEffect.Release(TimeoutAction.WITHHOLD_HELD))));
    }

    @Test
    void aDecisionAfterReleaseIsRefused() {
        assertThatThrownBy(() -> machine.next(HoldState.RELEASED, new HoldEvent.Decided(APPROVE)))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void aSecondDecisionIsRefused() {
        assertThatThrownBy(() -> machine.next(HoldState.RESOLVED, new HoldEvent.Decided(APPROVE)))
                .isInstanceOf(IllegalStateException.class);
    }

    /**
     * The whole table: every (state, event) pair is either one of the allowed transitions above or refused. A new
     * state or event that nobody thought about fails here instead of slipping through.
     */
    @Test
    void everyTransitionOutsideTheTableIsRefused() {
        List<HoldEvent> events = List.of(new HoldEvent.Started(), new HoldEvent.SlaElapsed(),
                new HoldEvent.Decided(APPROVE), new HoldEvent.WindowClosed());
        Map<HoldState, List<Class<? extends HoldEvent>>> allowed = Map.of(
                HoldState.HELD, List.of(HoldEvent.Started.class),
                HoldState.AWAITING_REVIEW, List.of(HoldEvent.SlaElapsed.class, HoldEvent.Decided.class,
                        HoldEvent.WindowClosed.class),
                HoldState.ESCALATED, List.of(HoldEvent.SlaElapsed.class, HoldEvent.Decided.class,
                        HoldEvent.WindowClosed.class),
                HoldState.RESOLVED, List.of(),
                HoldState.RELEASED, List.of());

        for (HoldState state : HoldState.values()) {
            for (HoldEvent event : events) {
                if (allowed.get(state).contains(event.getClass())) {
                    assertThat(machine.next(state, event).state()).as("%s + %s", state, event).isNotNull();
                } else {
                    assertThatThrownBy(() -> machine.next(state, event)).as("%s + %s", state, event)
                            .isInstanceOf(IllegalStateException.class);
                }
            }
        }
    }

    @Test
    void onlyResolvedAndReleasedAreFinal() {
        assertThat(HoldState.values()).filteredOn(HoldState::isFinal)
                .containsExactlyInAnyOrder(HoldState.RESOLVED, HoldState.RELEASED);
    }
}
