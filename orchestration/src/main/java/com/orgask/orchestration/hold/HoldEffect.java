package com.orgask.orchestration.hold;

import java.util.Objects;

/** What the workflow must do after a transition, each run as an activity (effects as data). */
public sealed interface HoldEffect {

    /** Send the review request to the reviewer. */
    record NotifyReviewer() implements HoldEffect {
    }

    /** Remind or hand over to the next person, as for any human task (FR-C3). */
    record Escalate() implements HoldEffect {
    }

    /** Store the decision and submit the resulting answer. */
    record RecordDecision(HoldDecision decision) implements HoldEffect {

        public RecordDecision {
            Objects.requireNonNull(decision, "decision");
        }
    }

    /** Apply the timeout action and submit what it lets through. */
    record Release(TimeoutAction action) implements HoldEffect {

        public Release {
            Objects.requireNonNull(action, "action");
        }
    }
}
