package com.orgask.tools.mcp;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.orgask.core.SensitivityLabel;
import com.orgask.orchestration.agents.ToolCallResult;
import com.orgask.orchestration.agents.ToolCredential;
import com.orgask.orchestration.agents.ToolGrant;
import com.orgask.orchestration.agents.ToolPolicy;
import com.orgask.orchestration.agents.ToolServer;
import com.orgask.orchestration.agents.ToolSession;
import com.orgask.orchestration.agents.ToolSpec;
import java.net.URI;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/**
 * ADR-0025 against GitHub's hosted MCP server, through {@link McpToolGateway} and {@link ToolPolicy}. Opt-in: skipped
 * unless {@code ORGASK_TOOL_GITHUB_TOKEN} (a fine-grained, read-only token) and {@code GITHUB_MCP_REPO} ({@code owner/repo})
 * are set; optional {@code GITHUB_MCP_URL}. CI never sets them. Prints names, counts and sizes only, never repository
 * content or the token.
 */
@Timeout(120)
class McpGithubLiveIT {

    private static final Pattern WRITE_TOOL = Pattern.compile(
            "^(create|update|delete|add|remove|merge|push|fork|assign|close|reopen|dismiss|request|submit|mark|run|cancel|rerun|star|unstar)_.*");

    private static String token;
    private static String owner;
    private static String repo;
    private static ToolSession session;
    private static List<ToolSpec> tools;

    @BeforeAll
    static void connect() {
        token = System.getenv("ORGASK_TOOL_GITHUB_TOKEN");
        assumeTrue(token != null && !token.isBlank(), "set ORGASK_TOOL_GITHUB_TOKEN to run against GitHub");
        String fullRepo = System.getenv("GITHUB_MCP_REPO");
        assumeTrue(fullRepo != null && fullRepo.matches("[\\w.-]+/[\\w.-]+"), "set GITHUB_MCP_REPO=owner/repo");
        owner = fullRepo.split("/")[0];
        repo = fullRepo.split("/")[1];
        String url = System.getenv("GITHUB_MCP_URL");
        ToolServer github = new ToolServer(UUID.randomUUID(), "GitHub",
                URI.create(url == null || url.isBlank() ? "https://api.githubcopilot.com/mcp/" : url),
                Map.of("X-MCP-Readonly", "true", "X-MCP-Toolsets", "repos,issues"));
        session = new McpToolGateway().open(github, new ToolCredential(token), ToolPolicy.CALL_TIMEOUT);
        tools = session.tools();
    }

    @AfterAll
    static void close() {
        if (session != null) {
            session.close();
        }
    }

    @Test
    void readOnlyModeOffersOnlyReadTools() {
        LiveReport report = new LiveReport("tools", token);
        report.line("%d tools: %s", tools.size(), tools.stream().map(ToolSpec::name).toList());
        List<String> writes = tools.stream().map(ToolSpec::name).filter(n -> WRITE_TOOL.matcher(n).matches()).toList();
        report.line("write-looking tools: %s", writes);
        report.print();

        assertThat(tools).isNotEmpty();
        assertThat(writes).isEmpty();
    }

    @Test
    void thePolicyOffersOnlyScopedToolsAndRefusesOtherRepositories() {
        ToolPolicy policy = new ToolPolicy(new ToolGrant(UUID.randomUUID(), "GitHub",
                Set.of("list_issues", "issue_read", "search_code", "list_issue_types"),
                List.of(Map.of("owner", owner, "repo", repo)), SensitivityLabel.CONFIDENTIAL));
        List<String> offered = policy.offered(tools).stream().map(ToolSpec::name).toList();
        boolean otherRepoAllowed = policy.check(tools, "list_issues",
                Map.of("owner", "github", "repo", "github-mcp-server")).allowed();
        LiveReport report = new LiveReport("policy", token);
        report.line("offered under owner/repo scopes: %s", offered);
        report.line("a call on github/github-mcp-server allowed: %s", otherRepoAllowed);
        report.print();

        assertThat(offered).contains("list_issues").doesNotContain("search_code", "list_issue_types");
        assertThat(otherRepoAllowed).isFalse();
    }

    @Test
    void listsTheIssuesOfTheTestRepository() {
        ToolCallResult result = session.call("list_issues", Map.of("owner", owner, "repo", repo));
        ToolPolicy.Output output = ToolPolicy.cap(result.text());
        LiveReport report = new LiveReport("list_issues", token);
        report.line("outcome %s, %d chars, truncated %s", result.outcome(), output.fullChars(), output.truncated());
        report.print();

        assertThat(result.outcome()).isEqualTo(ToolCallResult.Outcome.OK);
    }

    @Test
    void aMissingRepositoryIsAnErrorResult() {
        ToolCallResult result = session.call("list_issues", Map.of("owner", owner, "repo", "orgask-no-such-repo"));
        LiveReport report = new LiveReport("missing", token);
        report.line("outcome %s", result.outcome());
        report.print();

        assertThat(result.outcome()).isEqualTo(ToolCallResult.Outcome.ERROR);
    }
}
