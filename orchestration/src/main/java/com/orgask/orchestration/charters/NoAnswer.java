package com.orgask.orchestration.charters;

/** One request got nothing usable. The review goes on without it and says what is missing. */
final class NoAnswer extends RuntimeException {

    private static final long serialVersionUID = 1L;

    private final boolean atLimit;

    NoAnswer(String message, boolean atLimit) {
        super(message, null, false, false);
        this.atLimit = atLimit;
    }

    /** Whether the review has used all its calls, so that no other request will get an answer either. */
    boolean atLimit() {
        return atLimit;
    }
}
