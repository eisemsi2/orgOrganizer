package com.orgask.orchestration.hold;

import java.util.Objects;

/** What can happen to a hold. The workflow turns signals and timers into these. */
public sealed interface HoldEvent {

    /** The hold was created and the reviewer should be told. */
    record Started() implements HoldEvent {
    }

    /** The reviewer's SLA passed without a decision. */
    record SlaElapsed() implements HoldEvent {
    }

    /** Someone decided. */
    record Decided(HoldDecision decision) implements HoldEvent {

        public Decided {
            Objects.requireNonNull(decision, "decision");
        }
    }

    /** The reserved window ended. */
    record WindowClosed() implements HoldEvent {
    }
}
