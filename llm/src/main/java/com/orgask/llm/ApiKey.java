package com.orgask.llm;

import java.util.Objects;

/** An API key. Its {@link #toString()} never reveals the value, so it is safe in logs and exception messages. */
public final class ApiKey {

    private final String value;

    public ApiKey(String value) {
        Objects.requireNonNull(value, "value");
        if (value.isBlank()) {
            throw new IllegalArgumentException("API key is blank");
        }
        this.value = value;
    }

    /** The secret itself: pass it only to the HTTP client. */
    public String reveal() {
        return value;
    }

    @Override
    public String toString() {
        return "ApiKey[***]";
    }
}
