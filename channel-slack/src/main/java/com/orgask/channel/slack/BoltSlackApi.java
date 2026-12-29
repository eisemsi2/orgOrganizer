package com.orgask.channel.slack;

import com.slack.api.Slack;
import com.slack.api.methods.MethodsClient;
import com.slack.api.methods.SlackApiException;
import com.slack.api.methods.SlackApiTextResponse;
import com.slack.api.model.User;
import com.slack.api.model.view.View;
import java.io.IOException;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * {@link SlackApi} over Slack's Web API with the bot token. Timeouts, HTTP 429/5xx and Slack's transient error codes
 * are {@link SlackException.Kind#TRANSIENT}; everything else is permanent. Messages carry Slack's error code only.
 */
public final class BoltSlackApi implements SlackApi {

    /** Slack error codes worth retrying (https://docs.slack.dev/reference/methods: common errors). */
    private static final Set<String> TRANSIENT_ERRORS =
            Set.of("ratelimited", "internal_error", "fatal_error", "service_unavailable", "request_timeout");

    @FunctionalInterface
    private interface Call<T> {
        T call() throws IOException, SlackApiException;
    }

    private final MethodsClient client;

    /** Slack's Web API at its public address. */
    public static BoltSlackApi connect(SlackToken botToken) {
        return new BoltSlackApi(Slack.getInstance(), botToken);
    }

    public BoltSlackApi(Slack slack, SlackToken botToken) {
        Objects.requireNonNull(slack, "slack");
        this.client = slack.methods(Objects.requireNonNull(botToken, "botToken").value());
    }

    @Override
    public SlackWorkspace workspace() {
        var response = send("auth.test", () -> client.authTest(r -> r), null);
        return new SlackWorkspace(response.getTeamId(), response.getTeam());
    }

    @Override
    public Optional<SlackUser> user(String userId) {
        var response = send("users.info", () -> client.usersInfo(r -> r.user(userId)), "user_not_found");
        return Optional.ofNullable(response).map(r -> member(r.getUser()));
    }

    @Override
    public Optional<SlackUser> userByEmail(String email) {
        var response = send("users.lookupByEmail", () -> client.usersLookupByEmail(r -> r.email(email)), "users_not_found");
        return Optional.ofNullable(response).map(r -> member(r.getUser()));
    }

    @Override
    public String openDm(String userId) {
        return send("conversations.open", () -> client.conversationsOpen(r -> r.users(List.of(userId))), null)
                .getChannel().getId();
    }

    @Override
    public MessageRef post(String channel, SlackMessage message, Optional<String> threadTs) {
        var response = send("chat.postMessage", () -> client.chatPostMessage(r -> r.channel(channel)
                .text(message.text()).blocks(message.blocks()).threadTs(threadTs.orElse(null))
                .unfurlLinks(false).unfurlMedia(false)), null);
        return new MessageRef(response.getChannel(), response.getTs());
    }

    @Override
    public void update(MessageRef message, SlackMessage replacement) {
        send("chat.update", () -> client.chatUpdate(r -> r.channel(message.channel()).ts(message.ts())
                .text(replacement.text()).blocks(replacement.blocks())), null);
    }

    @Override
    public void openModal(String triggerId, View view) {
        send("views.open", () -> client.viewsOpen(r -> r.triggerId(triggerId).view(view)), null);
    }

    private static SlackUser member(User user) {
        return new SlackUser(user.getId(), String.valueOf(user.getTeamId()),
                Optional.ofNullable(user.getProfile()).map(User.Profile::getEmail),
                user.isBot(), user.isDeleted(), user.isRestricted() || user.isUltraRestricted());
    }

    /** Calls Slack; {@code absentError} is the error code that means "no such thing" (returns null). */
    private static <T extends SlackApiTextResponse> T send(String method, Call<T> call, String absentError) {
        T response;
        try {
            response = call.call();
        } catch (SlackApiException e) {
            int status = e.getResponse().code();
            throw new SlackException(status == 429 || status >= 500 ? SlackException.Kind.TRANSIENT
                    : SlackException.Kind.PERMANENT, "slack " + method + ": HTTP " + status);
        } catch (IOException e) {
            throw new SlackException(SlackException.Kind.TRANSIENT,
                    "slack " + method + ": " + e.getClass().getSimpleName(), e);
        }
        if (response.isOk()) {
            return response;
        }
        String error = String.valueOf(response.getError());
        if (error.equals(absentError)) {
            return null;
        }
        throw new SlackException(TRANSIENT_ERRORS.contains(error) ? SlackException.Kind.TRANSIENT
                : SlackException.Kind.PERMANENT, "slack " + method + ": " + error);
    }
}
