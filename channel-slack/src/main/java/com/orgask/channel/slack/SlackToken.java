package com.orgask.channel.slack;

import java.util.Objects;

/** A Slack token (bot {@code xoxb-} or app-level {@code xapp-}). Never printed: {@link #toString()} is masked. */
public record SlackToken(String value) {

    public SlackToken {
        Objects.requireNonNull(value, "value");
        if (value.isBlank()) {
            throw new IllegalArgumentException("empty Slack token");
        }
    }

    @Override
    public String toString() {
        return "SlackToken[***]";
    }
}
