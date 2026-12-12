package com.orgask.channel.slack;

import java.util.Objects;

/** A posted message: its channel and Slack's id for it ({@code ts}). */
public record MessageRef(String channel, String ts) {

    public MessageRef {
        Objects.requireNonNull(channel, "channel");
        Objects.requireNonNull(ts, "ts");
    }
}
