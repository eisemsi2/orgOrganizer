package com.orgask.channel.slack;

import java.util.Objects;

/** A failed Slack call. Messages carry Slack's error code, never a token or message text. */
public final class SlackException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    public enum Kind {
        /** Worth retrying: timeouts, 5xx, rate limits. */
        TRANSIENT,
        /** Retrying won't help: invalid token, missing scope, unknown user or channel. */
        PERMANENT
    }

    private final Kind kind;

    public SlackException(Kind kind, String message) {
        super(message);
        this.kind = Objects.requireNonNull(kind, "kind");
    }

    public SlackException(Kind kind, String message, Throwable cause) {
        super(message, cause);
        this.kind = Objects.requireNonNull(kind, "kind");
    }

    public Kind kind() {
        return kind;
    }

    public boolean retryable() {
        return kind == Kind.TRANSIENT;
    }
}
