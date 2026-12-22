package com.orgask.llm.spike;

import static org.assertj.core.api.Assertions.assertThat;

import io.modelcontextprotocol.spec.McpSchema;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/**
 * Spike for FR-E3 (ADR-0009): does the MCP Java SDK work against GitHub's hosted MCP server, and what do we get?
 * Opt-in: skipped unless {@code GITHUB_MCP_TOKEN} and {@code GITHUB_MCP_REPO} are set (see {@link GithubMcp}). CI
 * never sets them. Prints only names, counts and sizes, never repository content, and never the token.
 */
@Timeout(120)
class McpGithubLiveIT {

    /** Tool names that would change something on GitHub. Read-only mode must hide all of them. */
    private static final Pattern WRITE_TOOL = Pattern.compile(
            "^(create|update|delete|add|remove|merge|push|fork|assign|close|reopen|dismiss|request|submit|mark|run|cancel|rerun|star|unstar)_.*");

    private static GithubMcp github;

    @BeforeAll
    static void connect() {
        github = GithubMcp.connectOrSkip();
    }

    @AfterAll
    static void close() {
        if (github != null) {
            github.close();
        }
    }

    @Test
    void readOnlyModeOffersOnlyReadTools() {
        SpikeReport report = new SpikeReport("tools", github.token);
        McpSchema.InitializeResult init = github.client.getCurrentInitializationResult();
        report.line("server %s %s, protocol %s", init.serverInfo().name(), init.serverInfo().version(),
                init.protocolVersion());

        List<McpSchema.Tool> tools = github.tools();
        report.line("%d tools with X-MCP-Readonly and toolsets %s", tools.size(), GithubMcp.TOOLSETS);
        for (McpSchema.Tool tool : tools) {
            McpSchema.ToolAnnotations a = tool.annotations();
            Object required = tool.inputSchema().getOrDefault("required", List.of());
            report.line("  %s readOnlyHint=%s required=%s outputSchema=%s", tool.name(),
                    a == null ? "-" : a.readOnlyHint(), required, tool.outputSchema() != null);
        }
        List<String> writes = tools.stream().map(McpSchema.Tool::name).filter(n -> WRITE_TOOL.matcher(n).matches())
                .toList();
        report.line("write-looking tools offered: %s", writes);
        report.print();

        assertThat(tools).as("the server offers tools").isNotEmpty();
        assertThat(writes).as("read-only mode hides every tool that changes something").isEmpty();
    }

    @Test
    void listsTheIssuesOfTheTestRepository() {
        SpikeReport report = new SpikeReport("list_issues", github.token);
        Set<String> names = github.tools().stream().map(McpSchema.Tool::name).collect(Collectors.toSet());
        report.line("list_issues offered: %s", names.contains("list_issues"));
        if (!names.contains("list_issues")) {
            report.print();
            assertThat(names).as("a tool to list issues").contains("list_issues");
        }

        long start = System.nanoTime();
        McpSchema.CallToolResult result = github.client.callTool(
                listIssues(github.owner, github.repo));
        long millis = (System.nanoTime() - start) / 1_000_000;
        report.line("isError=%s, %d content items, %d bytes of text, structuredContent=%s, %d ms", result.isError(),
                result.content().size(), GithubMcp.textBytes(result), result.structuredContent() != null, millis);
        report.print();

        assertThat(result.isError()).as("listing the test repository's issues works").isNotEqualTo(Boolean.TRUE);
    }

    /**
     * What a fine-grained token limited to one repository can read elsewhere. Not an assertion: the answer shapes the
     * ADR (if public repositories are readable, "only one repo" protects private data only).
     */
    @Test
    void reportsWhatTheTokenCanReadOutsideTheTestRepository() {
        SpikeReport report = new SpikeReport("scope", github.token);
        McpSchema.CallToolResult publicRepo = github.client.callTool(listIssues("github", "github-mcp-server"));
        report.line("a public repository outside the token: isError=%s, %d bytes", publicRepo.isError(),
                GithubMcp.textBytes(publicRepo));
        McpSchema.CallToolResult missing = github.client.callTool(listIssues(github.owner, "orgask-spike-no-such-repo"));
        report.line("a repository that doesn't exist (or is hidden): isError=%s", missing.isError());
        report.print();

        assertThat(missing.isError()).as("an unreadable repository is an error, not an empty list").isTrue();
    }

    private static McpSchema.CallToolRequest listIssues(String owner, String repo) {
        return McpSchema.CallToolRequest.builder("list_issues").arguments(Map.of("owner", owner, "repo", repo)).build();
    }
}
