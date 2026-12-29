package com.orgask.channel.slack;

import java.util.Objects;

/**
 * The workspace a token belongs to.
 *
 * @param id   Slack's team id ({@code T…}), which every payload carries
 * @param name as people see it in Slack
 */
public record SlackWorkspace(String id, String name) {

    public SlackWorkspace {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(name, "name");
    }
}
