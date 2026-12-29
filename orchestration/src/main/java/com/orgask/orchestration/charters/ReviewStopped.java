package com.orgask.orchestration.charters;

/** The review can't start or go on. The message says why, in words for the person who started it. */
public final class ReviewStopped extends RuntimeException {

    private static final long serialVersionUID = 1L;

    public ReviewStopped(String message) {
        super(message);
    }
}
