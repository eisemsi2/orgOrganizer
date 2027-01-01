package com.orgask.channel.slack;

import com.slack.api.Slack;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

/** What the setup check asks Slack about the app's two tokens (ADR-0038). It posts nothing and connects to nothing. */
public final class SlackSetup {

    /** Those of slack/manifest.yaml. */
    static final List<String> SCOPES = List.of("chat:write", "commands", "im:write", "users:read", "users:read.email");

    /** @param missingScopes empty also if Slack doesn't say which ones the token has */
    public record Bot(SlackWorkspace workspace, List<String> missingScopes) {}

    private final Slack slack;

    public SlackSetup() {
        this(Slack.getInstance());
    }

    SlackSetup(Slack slack) {
        this.slack = slack;
    }

    /** @throws SlackException if Slack doesn't accept the token */
    public Bot bot(SlackToken token) {
        var response = BoltSlackApi.send("auth.test", () -> slack.methods(token.value()).authTest(r -> r), null);
        List<String> scopes = response.getHttpResponseHeaders().entrySet().stream().filter(header -> "x-oauth-scopes".equalsIgnoreCase(header.getKey()))
                .map(Map.Entry::getValue).flatMap(List::stream).flatMap(line -> Arrays.stream(line.split(","))).map(String::strip).toList();
        return new Bot(new SlackWorkspace(response.getTeamId(), response.getTeam()),
                scopes.isEmpty() ? List.of() : SCOPES.stream().filter(scope -> !scopes.contains(scope)).toList());
    }

    /**
     * Gets an address for a Socket Mode connection and doesn't use it. With a second connection, Slack would send it a part of the real
     * questions.
     *
     * @throws SlackException if Slack doesn't accept the token for that
     */
    public void connection(SlackToken appToken) {
        BoltSlackApi.send("apps.connections.open", () -> slack.methods(appToken.value()).appsConnectionsOpen(r -> r), null);
    }
}
