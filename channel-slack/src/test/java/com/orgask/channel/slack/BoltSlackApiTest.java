package com.orgask.channel.slack;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.slack.api.Slack;
import com.slack.api.SlackConfig;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** The real Slack client against a local stub of Slack's Web API: request shape and how errors are classified. */
class BoltSlackApiTest {

    private HttpServer server;
    private final Map<String, Reply> replies = new ConcurrentHashMap<>();
    private final List<String> requests = new ArrayList<>();
    private BoltSlackApi api;
    private SlackSetup setup;

    private record Reply(int status, String body, Map<String, String> headers) {

        Reply(int status, String body) {
            this(status, body, Map.of());
        }
    }

    @BeforeEach
    void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/api/", exchange -> {
            String method = exchange.getRequestURI().getPath().substring("/api/".length());
            String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            synchronized (requests) {
                requests.add(method + " " + URLDecoder.decode(body, StandardCharsets.UTF_8)
                        + " auth=" + exchange.getRequestHeaders().getFirst("Authorization"));
            }
            Reply reply = replies.getOrDefault(method, new Reply(200, "{\"ok\": false, \"error\": \"unknown_method\"}"));
            byte[] bytes = reply.body().getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            reply.headers().forEach(exchange.getResponseHeaders()::add);
            exchange.sendResponseHeaders(reply.status(), bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        server.start();
        SlackConfig config = new SlackConfig();
        config.setMethodsEndpointUrlPrefix("http://127.0.0.1:" + server.getAddress().getPort() + "/api/");
        api = new BoltSlackApi(Slack.getInstance(config), new SlackToken("xoxb-test-token"));
        setup = new SlackSetup(Slack.getInstance(config));
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    @Test
    void saysWhichWorkspaceTheTokenBelongsTo() {
        replies.put("auth.test", new Reply(200, """
                {"ok": true, "url": "https://acme.slack.com/", "team": "Acme", "user": "orgask", "team_id": "T0ACME",
                 "user_id": "U0BOT", "bot_id": "B0BOT"}"""));
        assertThat(api.workspace()).isEqualTo(new SlackWorkspace("T0ACME", "Acme"));

        replies.put("auth.test", new Reply(200, "{\"ok\": false, \"error\": \"invalid_auth\"}"));
        assertThatThrownBy(() -> api.workspace()).isInstanceOf(SlackException.class)
                .hasMessage("slack auth.test: invalid_auth").hasMessageNotContaining("xoxb");
    }

    // ------------------------------------------------------------------ the setup check (ADR-0038)

    @Test
    void saysWhichScopesTheBotTokenLacks() {
        String body = "{\"ok\": true, \"team\": \"Acme\", \"team_id\": \"T0ACME\"}";
        replies.put("auth.test", new Reply(200, body, Map.of("x-oauth-scopes", "chat:write,commands, im:write,users:read,files:read")));
        assertThat(setup.bot(new SlackToken("xoxb-test-token"))).isEqualTo(new SlackSetup.Bot(new SlackWorkspace("T0ACME", "Acme"), List.of("users:read.email")));

        replies.put("auth.test", new Reply(200, body));
        assertThat(setup.bot(new SlackToken("xoxb-test-token")).missingScopes()).as("Slack didn't say, so nobody knows").isEmpty();
    }

    @Test
    void theScopesAreThoseOfTheAppWeTellPeopleToCreate() throws IOException {
        String manifest = Files.readString(Path.of("../slack/manifest.yaml"));
        List<String> scopes = manifest.substring(manifest.indexOf("    bot:\n"), manifest.indexOf("\nsettings:")).lines().skip(1)
                .map(line -> line.replaceAll("^ *- (\\S+).*", "$1")).toList();

        assertThat(SlackSetup.SCOPES).containsExactlyInAnyOrderElementsOf(scopes);
    }

    @Test
    void triesWhetherTheAppTokenCouldConnect() {
        replies.put("apps.connections.open", new Reply(200, "{\"ok\": true, \"url\": \"wss://nobody.connects.test\"}"));
        setup.connection(new SlackToken("xapp-test-token"));
        assertThat(request("apps.connections.open")).contains("auth=Bearer xapp-test-token");

        replies.put("apps.connections.open", new Reply(200, "{\"ok\": false, \"error\": \"missing_scope\"}"));
        assertThatThrownBy(() -> setup.connection(new SlackToken("xapp-test-token"))).isInstanceOfSatisfying(SlackException.class, e -> {
            assertThat(e.error()).contains("missing_scope");
            assertThat(e.getMessage()).doesNotContain("xapp");
        });
    }

    @Test
    void readsAMemberAndTreatsAnUnknownOneAsAbsent() {
        replies.put("users.info", new Reply(200, """
                {"ok": true, "user": {"id": "U1", "team_id": "T0ACME", "is_bot": false, "deleted": false,
                 "is_restricted": true, "is_ultra_restricted": false, "profile": {"email": "carol@acme.test"}}}"""));
        assertThat(api.user("U1")).contains(new SlackUser("U1", "T0ACME", Optional.of("carol@acme.test"), false, false, true));

        replies.put("users.info", new Reply(200, "{\"ok\": false, \"error\": \"user_not_found\"}"));
        assertThat(api.user("U404")).isEmpty();
        replies.put("users.lookupByEmail", new Reply(200, "{\"ok\": false, \"error\": \"users_not_found\"}"));
        assertThat(api.userByEmail("nobody@acme.test")).isEmpty();
    }

    @Test
    void postsWithTheBotTokenInAThreadAndWithoutUnfurling() {
        replies.put("conversations.open", new Reply(200, "{\"ok\": true, \"channel\": {\"id\": \"D0DM\"}}"));
        replies.put("chat.postMessage", new Reply(200, "{\"ok\": true, \"channel\": \"D0DM\", \"ts\": \"1700000000.000200\"}"));

        String dm = api.openDm("U1");
        MessageRef posted = api.post(dm, SlackMessages.asked("VP Engineering", "Ready?"), Optional.of("1700000000.000100"));

        assertThat(posted).isEqualTo(new MessageRef("D0DM", "1700000000.000200"));
        String post = request("chat.postMessage");
        assertThat(post).startsWith("chat.postMessage").contains("channel=D0DM").contains("thread_ts=1700000000.000100")
                .contains("unfurl_links=0").contains("unfurl_media=0").contains("link_names=0").contains("VP Engineering")
                .contains("auth=Bearer xoxb-test-token");
        assertThat(request("conversations.open")).contains("users=U1");
    }

    /** The SDK may call auth.test first (it learns the team for its rate-limit bookkeeping), so find by method. */
    private String request(String method) {
        synchronized (requests) {
            return requests.stream().filter(r -> r.startsWith(method + " ")).reduce((first, second) -> second).orElseThrow();
        }
    }

    @Test
    void rateLimitsServerErrorsAndSlackOutagesAreTransient() {
        for (Reply reply : List.of(new Reply(429, "{\"ok\": false, \"error\": \"ratelimited\"}"),
                new Reply(503, "upstream unavailable"),
                new Reply(200, "{\"ok\": false, \"error\": \"internal_error\"}"),
                new Reply(200, "{\"ok\": false, \"error\": \"ratelimited\"}"))) {
            replies.put("chat.update", reply);
            assertThatThrownBy(() -> api.update(new MessageRef("D0DM", "1.1"), SlackMessages.asked("N", "Q")))
                    .as(reply.toString())
                    .isInstanceOfSatisfying(SlackException.class, e -> assertThat(e.retryable()).isTrue());
        }
    }

    @Test
    void authScopeAndNotFoundErrorsArePermanentAndNameOnlySlacksCode() {
        for (String error : List.of("invalid_auth", "missing_scope", "channel_not_found", "expired_trigger_id")) {
            replies.put("views.open", new Reply(200, "{\"ok\": false, \"error\": \"" + error + "\"}"));
            assertThatThrownBy(() -> api.openModal("trigger", SlackViews.noLongerOpen()))
                    .as(error)
                    .isInstanceOfSatisfying(SlackException.class, e -> {
                        assertThat(e.retryable()).isFalse();
                        assertThat(e.getMessage()).contains(error).doesNotContain("xoxb");
                    });
        }
    }

    @Test
    void anUnreachableSlackIsTransient() {
        server.stop(0);

        assertThatThrownBy(() -> api.openDm("U1"))
                .isInstanceOfSatisfying(SlackException.class, e -> assertThat(e.retryable()).isTrue());
    }
}
