package com.orgask.orchestration.agents;

/**
 * A tool server couldn't be used at all: unreachable, or it refused the credential. The message names the kind and
 * at most a status code or exception class, never a token, a request or a response body.
 */
public final class ToolGatewayException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    public enum Kind {
        /** The server refused the credential (HTTP 401 or 403, or a malformed token). */
        AUTH,
        /** Unreachable, timed out, or failed in a way retrying may fix. */
        UNAVAILABLE,
        /** The server answered something that isn't valid MCP. */
        PROTOCOL
    }

    private final Kind kind;

    public ToolGatewayException(Kind kind, String message) {
        super(message);
        this.kind = kind;
    }

    public Kind kind() {
        return kind;
    }
}
