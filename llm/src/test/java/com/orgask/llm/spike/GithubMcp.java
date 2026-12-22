package com.orgask.llm.spike;

import static org.junit.jupiter.api.Assumptions.assumeTrue;

import io.modelcontextprotocol.client.McpClient;
import io.modelcontextprotocol.client.McpSyncClient;
import io.modelcontextprotocol.client.transport.HttpClientStreamableHttpTransport;
import io.modelcontextprotocol.spec.McpSchema;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

/**
 * Connection to GitHub's hosted MCP server for the spike, from environment variables only:
 * <ul>
 *   <li>{@code GITHUB_MCP_TOKEN}: a fine-grained, read-only personal access token (required; the test skips without it);
 *   <li>{@code GITHUB_MCP_REPO}: {@code owner/repo} of the test repository (required);
 *   <li>{@code GITHUB_MCP_URL}: the server, default {@code https://api.githubcopilot.com/mcp/}.
 * </ul>
 * Every request asks for read-only tools from the {@code repos} and {@code issues} toolsets only.
 */
final class GithubMcp {

    static final String TOOLSETS = "repos,issues";

    final String token;
    final String owner;
    final String repo;
    final McpSyncClient client;

    private GithubMcp(String token, String owner, String repo, McpSyncClient client) {
        this.token = token;
        this.owner = owner;
        this.repo = repo;
        this.client = client;
    }

    /** Connects and initializes, or skips the calling test when the environment isn't set. */
    static GithubMcp connectOrSkip() {
        String token = System.getenv("GITHUB_MCP_TOKEN");
        assumeTrue(token != null && !token.isBlank(), "set GITHUB_MCP_TOKEN to run the MCP spike");
        String fullRepo = System.getenv("GITHUB_MCP_REPO");
        assumeTrue(fullRepo != null && fullRepo.matches("[\\w.-]+/[\\w.-]+"), "set GITHUB_MCP_REPO=owner/repo");
        URI url = URI.create(env("GITHUB_MCP_URL", "https://api.githubcopilot.com/mcp/"));

        HttpClientStreamableHttpTransport transport = HttpClientStreamableHttpTransport
                .builder(url.getScheme() + "://" + url.getAuthority())
                .endpoint(url.getPath().isEmpty() ? "/" : url.getPath())
                .connectTimeout(Duration.ofSeconds(10))
                .maxResponseSize(4 * 1024 * 1024)
                .addHttpRequestCustomizer((request, method, endpoint, body, context) -> request
                        .header("Authorization", "Bearer " + token)
                        .header("X-MCP-Readonly", "true")
                        .header("X-MCP-Toolsets", TOOLSETS))
                .build();
        McpSyncClient client = McpClient.sync(transport)
                .clientInfo(McpSchema.Implementation.builder("orgask-spike", "0").build())
                .initializationTimeout(Duration.ofSeconds(30))
                .requestTimeout(Duration.ofSeconds(60))
                .build();
        client.initialize();
        String[] parts = fullRepo.split("/");
        return new GithubMcp(token, parts[0], parts[1], client);
    }

    /** Every tool the server offers, across pages. */
    List<McpSchema.Tool> tools() {
        List<McpSchema.Tool> all = new ArrayList<>();
        String cursor = null;
        do {
            McpSchema.ListToolsResult page = cursor == null ? client.listTools() : client.listTools(cursor);
            all.addAll(page.tools());
            cursor = page.nextCursor();
        } while (cursor != null && !cursor.isBlank());
        return all;
    }

    /** The UTF-8 size of a tool result's text content, without looking at what it says. */
    static int textBytes(McpSchema.CallToolResult result) {
        return result.content().stream()
                .filter(McpSchema.TextContent.class::isInstance)
                .map(McpSchema.TextContent.class::cast)
                .mapToInt(t -> t.text().getBytes(StandardCharsets.UTF_8).length)
                .sum();
    }

    static String text(McpSchema.CallToolResult result) {
        StringBuilder text = new StringBuilder();
        result.content().stream()
                .filter(McpSchema.TextContent.class::isInstance)
                .map(McpSchema.TextContent.class::cast)
                .forEach(t -> text.append(t.text()));
        return text.toString();
    }

    void close() {
        client.closeGracefully();
    }

    static String env(String name, String fallback) {
        String value = System.getenv(name);
        return value == null || value.isBlank() ? fallback : value;
    }
}
