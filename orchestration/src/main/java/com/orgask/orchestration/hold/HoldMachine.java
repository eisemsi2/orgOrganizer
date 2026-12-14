package com.orgask.orchestration.hold;

import java.util.List;
import java.util.Objects;

/**
 * The lifecycle of one hold as a state machine (ADR-0022 §7). {@link #next} is pure: it returns the new state and
 * the effects to run, and throws for a transition the table doesn't allow. That makes it safe for Temporal replay
 * and testable without Temporal.
 *
 * <pre>
 * HELD            + Started      → AWAITING_REVIEW  [NotifyReviewer]
 * AWAITING_REVIEW + SlaElapsed   → ESCALATED        [Escalate]
 * ESCALATED       + SlaElapsed   → ESCALATED        [Escalate]
 * AWAITING_REVIEW | ESCALATED + Decided(d)    → RESOLVED  [RecordDecision(d)]
 * AWAITING_REVIEW | ESCALATED + WindowClosed  → RELEASED  [Release(onTimeout)]
 * anything else   → IllegalStateException (e.g. a decision after release)
 * </pre>
 *
 * @param onTimeout the hold's timeout action, used by the WindowClosed transition
 */
public record HoldMachine(TimeoutAction onTimeout) {

    public HoldMachine {
        Objects.requireNonNull(onTimeout, "onTimeout");
    }

    /**
     * One step of the machine. Pure: no clock, no I/O, no logging, so replaying the same events always gives the same
     * transitions.
     *
     * @throws IllegalStateException for a pair the table doesn't allow, e.g. a decision after the hold was released
     */
    public Transition next(HoldState state, HoldEvent event) {
        Objects.requireNonNull(state, "state");
        Objects.requireNonNull(event, "event");
        // Decidable: the reviewer has been told and the hold hasn't ended. Both open states accept the same events.
        boolean open = state == HoldState.AWAITING_REVIEW || state == HoldState.ESCALATED;

        // One case per row of the table above. Each case matches the event's type (record patterns over the sealed
        // HoldEvent) and guards on the state; the first match wins.
        return switch (event) {
            case HoldEvent.Started _ when state == HoldState.HELD ->
                    to(HoldState.AWAITING_REVIEW, new HoldEffect.NotifyReviewer());
            case HoldEvent.SlaElapsed _ when open ->
                    to(HoldState.ESCALATED, new HoldEffect.Escalate());
            case HoldEvent.Decided(HoldDecision decision) when open ->
                    to(HoldState.RESOLVED, new HoldEffect.RecordDecision(decision));
            case HoldEvent.WindowClosed _ when open ->
                    to(HoldState.RELEASED, new HoldEffect.Release(onTimeout));
            // Every other pair: a second decision, a decision after release, an event before the reviewer was told,
            // anything at all after a final state. Refused loudly rather than ignored, so a bug can't change an
            // answer that already went up.
            default -> throw new IllegalStateException("a hold in state %s can't accept %s"
                    .formatted(state, event.getClass().getSimpleName()));
        };
    }

    private static Transition to(HoldState state, HoldEffect effect) {
        return new Transition(state, List.of(effect));
    }

    public record Transition(HoldState state, List<HoldEffect> effects) {

        public Transition {
            Objects.requireNonNull(state, "state");
            effects = List.copyOf(effects);
        }
    }
}
