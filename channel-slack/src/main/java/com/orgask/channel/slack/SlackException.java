package com.orgask.channel.slack;

import java.util.Objects;
import java.util.Optional;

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
    private final String error;

    public SlackException(Kind kind, String message) {
        this(kind, message, (String) null);
    }

    /** @param error Slack's code, such as {@code missing_scope} */
    SlackException(Kind kind, String message, String error) {
        super(message);
        this.kind = Objects.requireNonNull(kind, "kind");
        this.error = error;
    }

    public SlackException(Kind kind, String message, Throwable cause) {
        super(message, cause);
        this.kind = Objects.requireNonNull(kind, "kind");
        this.error = null;
    }

    /** Slack's code for what went wrong, such as {@code missing_scope}, if Slack answered at all. */
    public Optional<String> error() {
        return Optional.ofNullable(error);
    }

    public Kind kind() {
        return kind;
    }

    public boolean retryable() {
        return kind == Kind.TRANSIENT;
    }
}
