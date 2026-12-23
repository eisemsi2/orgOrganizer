package com.orgask.orchestration.agents;

import java.util.Objects;

/**
 * A user's token for a tool server, resolved from their {@code user_credentials} reference just before use. Its
 * {@link #toString()} never reveals the value, so it is safe in logs and exception messages (NFR-17).
 */
public final class ToolCredential {

    private final String token;

    public ToolCredential(String token) {
        Objects.requireNonNull(token, "token");
        if (token.isBlank()) {
            throw new IllegalArgumentException("tool credential is blank");
        }
        this.token = token;
    }

    /** The secret itself: pass it only to the HTTP client. */
    public String reveal() {
        return token;
    }

    @Override
    public String toString() {
        return "ToolCredential[***]";
    }
}
