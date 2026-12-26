package com.orgask.orchestration.agents;

import java.util.Objects;

/**
 * A user's token for a tool server, resolved from their {@code user_credentials} reference just before use. Its
 * {@link #toString()} never reveals the value, so it is safe in logs and exception messages (NFR-17).
 */
public final class ToolCredential {

    /**
     * The only references a tool credential may name: environment variables set aside for tool tokens. A tenant admin
     * chooses both the reference and the server it is sent to, so any other variable (the database password, a model
     * key) could be sent to a server of theirs.
     */
    public static final String REFERENCE_PREFIX = "env:ORGASK_TOOL_";

    private static final java.util.regex.Pattern REFERENCE =
            java.util.regex.Pattern.compile("env:ORGASK_TOOL_[A-Za-z0-9_]+");

    /** Whether {@code reference} may be resolved for a tool server. */
    public static boolean allowedReference(String reference) {
        return reference != null && REFERENCE.matcher(reference).matches();
    }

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
