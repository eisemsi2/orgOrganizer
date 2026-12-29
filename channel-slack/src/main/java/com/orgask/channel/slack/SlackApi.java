package com.orgask.channel.slack;

import com.slack.api.model.view.View;
import java.util.Optional;

/**
 * The Slack Web API calls OrgAsk makes, as our own port (ADR-0020): Bolt's client implements it in production, and a
 * fake in tests, so no test talks to Slack. Calls throw {@link SlackException}.
 */
public interface SlackApi {

    /** {@code auth.test}: the workspace the bot token belongs to. */
    SlackWorkspace workspace();

    /** {@code users.info}; empty if Slack doesn't know the user. */
    Optional<SlackUser> user(String userId);

    /** {@code users.lookupByEmail}; empty if no member has that email. */
    Optional<SlackUser> userByEmail(String email);

    /** {@code conversations.open}: the bot's DM channel with a member. Case content is posted only to these. */
    String openDm(String userId);

    /** {@code chat.postMessage}, as a reply in a thread when {@code threadTs} is given. */
    MessageRef post(String channel, SlackMessage message, Optional<String> threadTs);

    /** {@code chat.update}. */
    void update(MessageRef message, SlackMessage replacement);

    /** {@code views.open}: a modal, within 3 seconds of the interaction that gave the trigger id. */
    void openModal(String triggerId, View view);
}
