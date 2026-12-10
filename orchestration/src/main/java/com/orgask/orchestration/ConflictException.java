package com.orgask.orchestration;

/** The request is valid but the thing is not in a state that allows it. */
public final class ConflictException extends RuntimeException {

    public ConflictException(String message) {
        super(message);
    }
}
