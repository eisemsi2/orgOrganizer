package com.orgask.tools.mcp;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import com.orgask.orchestration.agents.ToolCallResult;
import com.orgask.orchestration.agents.ToolCredential;
import com.orgask.orchestration.agents.ToolGatewayException;
import com.orgask.orchestration.agents.ToolServer;
import com.orgask.orchestration.agents.ToolSession;
import com.orgask.orchestration.agents.ToolSpec;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** ADR-0025 §7: the MCP gateway against a local stub server (no network beyond the loopback interface). */
class McpToolGatewayTest {

    private static final String TOKEN = "github_pat_test0123456789";

    private StubMcpServer stub;
    private final McpToolGateway gateway = new McpToolGateway();

    @BeforeEach
    void start() {
        stub = new StubMcpServer();
        Map<String, List<String>> tools = new LinkedHashMap<>();
        tools.put("list_issues", List.of("owner", "repo"));
        tools.put("search_code", List.of("query"));
        stub.tools(tools);
    }

    @AfterEach
    void stop() {
        stub.close();
    }

    @Test
    void sendsTheUsersTokenAndTheServersHeadersOnEveryRequest() {
        try (ToolSession session = open(Map.of("X-MCP-Readonly", "true", "X-MCP-Toolsets", "repos,issues"))) {
            session.tools();
            session.call("list_issues", Map.of("owner", "acme", "repo", "web"));
        }

        assertThat(stub.requests()).extracting(StubMcpServer.Recorded::rpcMethod)
                .contains("initialize", "tools/list", "tools/call");
        assertThat(stub.requests()).allSatisfy(r -> {
            assertThat(r.header("Authorization")).isEqualTo("Bearer " + TOKEN);
            assertThat(r.header("X-MCP-Readonly")).isEqualTo("true");
            assertThat(r.header("X-MCP-Toolsets")).isEqualTo("repos,issues");
        });
    }

    @Test
    void listsEveryToolAcrossPages() {
        stub.pageSize(1);

        try (ToolSession session = open(Map.of())) {
            assertThat(session.tools()).extracting(ToolSpec::name).containsExactly("list_issues", "search_code");
            assertThat(session.tools().getFirst().inputSchema()).containsKey("properties");
            assertThat(session.tools().getFirst().description()).isEqualTo("Does list_issues");
        }
    }

    @Test
    @org.junit.jupiter.api.Timeout(30)
    void aServerThatNeverStopsPagingIsAProtocolFailureNotAnEndlessLoop() {   // review finding
        for (boolean repeat : List.of(true, false)) {
            stub.endlessPages(repeat);
            try (ToolSession session = open(Map.of())) {
                assertThatThrownBy(session::tools).isInstanceOfSatisfying(ToolGatewayException.class,
                        e -> assertThat(e.kind()).isEqualTo(ToolGatewayException.Kind.PROTOCOL));
            }
        }
        assertThat(stub.requests().stream().filter(r -> r.rpcMethod().equals("tools/list")).count())
                .as("bounded").isLessThanOrEqualTo(2L * (McpToolGateway.MAX_TOOL_PAGES + 1));
    }

    @Test
    void returnsATextResultWithTheArgumentsSent() {
        stub.onCall(params -> StubMcpServer.text(
                params.path("name").asString() + " " + params.path("arguments").path("repo").asString(), false));

        try (ToolSession session = open(Map.of())) {
            ToolCallResult result = session.call("list_issues", Map.of("owner", "acme", "repo", "web"));

            assertThat(result).isEqualTo(new ToolCallResult(ToolCallResult.Outcome.OK, "list_issues web"));
        }
    }

    @Test
    void aToolErrorIsAResultNotAnException() {
        stub.onCall(params -> StubMcpServer.text("repository not found", true));

        try (ToolSession session = open(Map.of())) {
            assertThat(session.call("list_issues", Map.of("owner", "acme", "repo", "gone")))
                    .isEqualTo(new ToolCallResult(ToolCallResult.Outcome.ERROR, "repository not found"));
        }
    }

    @Test
    void joinsTextContentAndNotesWhatIsLeftOut() {
        stub.onCall(params -> Map.of("content", List.of(
                Map.of("type", "text", "text", "first"),
                Map.of("type", "image", "data", "aGk=", "mimeType", "image/png"),
                Map.of("type", "text", "text", "second"))));

        try (ToolSession session = open(Map.of())) {
            assertThat(session.call("list_issues", Map.of()).text())
                    .isEqualTo("first\nsecond\n[1 non-text item left out]");
        }
    }

    @Test
    void passesOnAFilesTextWhichComesAsAnEmbeddedResource() {   // #52: how GitHub answers get_file_contents
        stub.onCall(params -> Map.of("content", List.of(
                Map.of("type", "text", "text", "successfully downloaded text file (SHA: abc123)"),
                Map.of("type", "resource", "resource", Map.of(
                        "uri", "repo://acme/web/contents/README.md",
                        "mimeType", "text/plain; charset=utf-8",
                        "text", "# Web\nRuns on port 8080.")))));

        try (ToolSession session = open(Map.of())) {
            assertThat(session.call("get_file_contents", Map.of()).text())
                    .isEqualTo("successfully downloaded text file (SHA: abc123)\n# Web\nRuns on port 8080.");
        }
    }

    @Test
    void leavesOutAnEmbeddedFileThatIsNotText() {   // #52
        stub.onCall(params -> Map.of("content", List.of(
                Map.of("type", "text", "text", "successfully downloaded binary file (SHA: abc123)"),
                Map.of("type", "resource", "resource", Map.of(
                        "uri", "repo://acme/web/contents/logo.png", "mimeType", "image/png", "blob", "aGk=")))));

        try (ToolSession session = open(Map.of())) {
            assertThat(session.call("get_file_contents", Map.of()).text())
                    .isEqualTo("successfully downloaded binary file (SHA: abc123)\n[1 non-text item left out]")
                    .doesNotContain("aGk=");
        }
    }

    @Test
    void aSlowCallTimesOutAsAResult() {
        stub.callDelay(Duration.ofSeconds(3));

        try (ToolSession session = gateway.open(server(Map.of()), new ToolCredential(TOKEN), Duration.ofMillis(500))) {
            assertThat(session.call("list_issues", Map.of()).outcome()).isEqualTo(ToolCallResult.Outcome.TIMED_OUT);
        }
    }

    @Test
    void aRefusedTokenIsAnAuthFailureThatNeverShowsTheToken() {
        stub.status(401);

        ToolGatewayException e = catchThrowableOfType(ToolGatewayException.class, () -> open(Map.of()));

        assertThat(e.kind()).isEqualTo(ToolGatewayException.Kind.AUTH);
        assertThat(e.getMessage()).doesNotContain(TOKEN);
        assertThat(e.getCause()).as("the SDK's exception holds a request snapshot with the Authorization header").isNull();
        assertThat(e.getSuppressed()).isEmpty();
    }

    @Test
    void anUnreachableServerIsUnavailable() {
        stub.close();

        ToolGatewayException e = catchThrowableOfType(ToolGatewayException.class, () -> open(Map.of()));

        assertThat(e.kind()).isEqualTo(ToolGatewayException.Kind.UNAVAILABLE);
    }

    @Test
    void aServerFailingMidSessionIsAnErrorResultForCalls() {
        try (ToolSession session = open(Map.of())) {
            stub.status(500);

            ToolCallResult result = session.call("list_issues", Map.of());

            assertThat(result.outcome()).isEqualTo(ToolCallResult.Outcome.ERROR);
            assertThat(result.text()).doesNotContain(TOKEN);
        }
    }

    private ToolSession open(Map<String, String> headers) {
        return gateway.open(server(headers), new ToolCredential(TOKEN), Duration.ofSeconds(5));
    }

    private ToolServer server(Map<String, String> headers) {
        return new ToolServer(UUID.randomUUID(), "GitHub", stub.endpoint(), headers);
    }
}
