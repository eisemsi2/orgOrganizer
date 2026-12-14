package com.orgask.orchestration.hold;

/** The states of one hold (ADR-0022 §7). Stored in the database, which rejects transitions {@link HoldMachine} doesn't allow. */
public enum HoldState {

    /** Created; the reviewer hasn't been told yet. */
    HELD,
    /** The reviewer has been notified and can decide. */
    AWAITING_REVIEW,
    /** The SLA passed at least once: reminded or handed to the next person (FR-C3). Still decidable. */
    ESCALATED,
    /** Final: someone decided. */
    RESOLVED,
    /** Final: the window ended without a decision and the timeout action ran. */
    RELEASED;

    public boolean isFinal() {
        return this == RESOLVED || this == RELEASED;
    }
}
