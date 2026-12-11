package com.orgask.channel.slack;

import java.util.Objects;
import java.util.Optional;

/**
 * What Slack says about a member (from {@code users.info} or {@code users.lookupByEmail}).
 *
 * @param guest true for single- and multi-channel guests ({@code is_restricted}, {@code is_ultra_restricted})
 */
public record SlackUser(String id, String teamId, Optional<String> email, boolean bot, boolean deleted, boolean guest) {

    public SlackUser {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(teamId, "teamId");
        Objects.requireNonNull(email, "email");
    }

    /** A full member of the workspace: not a bot, not deleted, not a guest, and with an email. */
    public boolean fullMember() {
        return !bot && !deleted && !guest && email.filter(e -> !e.isBlank()).isPresent();
    }
}
