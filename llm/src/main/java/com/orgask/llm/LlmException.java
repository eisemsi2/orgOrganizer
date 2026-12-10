package com.orgask.llm;

/**
 * A failed model call. Messages name the provider status or failure class only, never keys, prompts or answers.
 */
public final class LlmException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    /** Why the call failed, which decides whether retrying can help. */
    public enum Kind {
        /** Rate limit, server error, timeout or network failure: retrying later may succeed. */
        TRANSIENT,
        /** Rejected request, bad key, missing model or permission: retrying will not help. */
        PERMANENT,
        /** The model answered, but not with a JSON object matching the request. */
        INVALID_OUTPUT,
        /** The provider is not usable as configured (e.g. an unresolvable secret reference). */
        CONFIGURATION
    }

    private final Kind kind;

    public LlmException(Kind kind, String message) {
        super(message);
        this.kind = kind;
    }

    public LlmException(Kind kind, String message, Throwable cause) {
        super(message, cause);
        this.kind = kind;
    }

    public Kind kind() {
        return kind;
    }

    public boolean retryable() {
        return kind == Kind.TRANSIENT;
    }
}
