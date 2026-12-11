package com.orgask.channel.slack;

import java.util.Optional;

/**
 * The Slack Web API calls OrgAsk makes, as our own port (ADR-0020): Bolt's client implements it in production, and a
 * fake in tests, so no test talks to Slack. Calls throw {@link SlackException}.
 */
public interface SlackApi {

    /** {@code users.info}; empty if Slack doesn't know the user. */
    Optional<SlackUser> user(String userId);

    /** {@code users.lookupByEmail}; empty if no member has that email. */
    Optional<SlackUser> userByEmail(String email);
}
