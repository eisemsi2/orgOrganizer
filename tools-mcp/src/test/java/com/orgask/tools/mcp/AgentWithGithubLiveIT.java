package com.orgask.tools.mcp;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.orgask.core.SensitivityLabel;
import com.orgask.llm.ApiKey;
import com.orgask.llm.LlmEndpoint;
import com.orgask.llm.OpenAiCompatibleLlmClient;
import com.orgask.orchestration.ClaimDraft;
import com.orgask.orchestration.agents.AgentAnswer;
import com.orgask.orchestration.agents.AgentRequest;
import com.orgask.orchestration.agents.LlmAgentAnswerer;
import com.orgask.orchestration.agents.ToolAccess;
import com.orgask.orchestration.agents.ToolCallRecord;
import com.orgask.orchestration.agents.ToolCredential;
import com.orgask.orchestration.agents.ToolGrant;
import com.orgask.orchestration.agents.ToolServer;
import com.orgask.orchestration.models.ProviderConfig;
import java.net.URI;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/**
 * ADR-0025 end to end at the agent: {@link LlmAgentAnswerer} with a real model and GitHub's MCP server through
 * {@link McpToolGateway}, the grant scoped to one repository. Opt-in: needs both {@code ORGASK_LIVE_LLM=true} with
 * {@code MODEL_API_KEY} (optional {@code ORGASK_LIVE_LLM_BASE_URL}, {@code ORGASK_LIVE_LLM_AGENT_MODEL}) and
 * {@code ORGASK_TOOL_GITHUB_TOKEN} with {@code GITHUB_MCP_REPO}. Prints tools, outcomes, counts and labels, never repository
 * content, the answer or a secret.
 */
@Timeout(300)
class AgentWithGithubLiveIT {

    @Test
    void theAgentReadsTheGrantedRepositoryAndItsClaimsCiteWhatItRead() {
        assumeTrue("true".equals(System.getenv("ORGASK_LIVE_LLM")), "set ORGASK_LIVE_LLM=true to call a real model");
        String key = System.getenv("MODEL_API_KEY");
        assumeTrue(key != null && !key.isBlank(), "set MODEL_API_KEY");
        String token = System.getenv("ORGASK_TOOL_GITHUB_TOKEN");
        assumeTrue(token != null && !token.isBlank(), "set ORGASK_TOOL_GITHUB_TOKEN to run against GitHub");
        String fullRepo = System.getenv("GITHUB_MCP_REPO");
        assumeTrue(fullRepo != null && fullRepo.matches("[\\w.-]+/[\\w.-]+"), "set GITHUB_MCP_REPO=owner/repo");
        String owner = fullRepo.split("/")[0];
        String repo = fullRepo.split("/")[1];

        ToolServer github = new ToolServer(UUID.randomUUID(), "GitHub",
                URI.create(env("GITHUB_MCP_URL", "https://api.githubcopilot.com/mcp/")),
                Map.of("X-MCP-Readonly", "true", "X-MCP-Toolsets", "repos,issues"));
        ToolGrant grant = new ToolGrant(github.id(), "GitHub", Set.of("get_file_contents", "list_issues", "list_commits"),
                List.of(Map.of("owner", owner, "repo", repo)), SensitivityLabel.CONFIDENTIAL);
        UUID holder = UUID.randomUUID();
        ProviderConfig provider = new ProviderConfig(UUID.randomUUID(), "live", ProviderConfig.OPENAI_COMPATIBLE,
                Optional.of(env("ORGASK_LIVE_LLM_BASE_URL", "https://api.meta.ai/v1")), "env:MODEL_API_KEY",
                Optional.of(env("ORGASK_LIVE_LLM_AGENT_MODEL", "muse-spark-1.3")), Optional.empty());

        AgentAnswer answer;
        try (OpenAiCompatibleLlmClient client = new OpenAiCompatibleLlmClient(
                new LlmEndpoint(provider.baseUrl().orElseThrow(), new ApiKey(key)), Duration.ofSeconds(120), 1)) {
            answer = new LlmAgentAnswerer(p -> client, new McpToolGateway()).answer(new AgentRequest(UUID.randomUUID(),
                    UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), "Repository bot",
                    Optional.of("Answers questions about the team's repository " + fullRepo + "."), Optional.empty(),
                    Optional.of(provider),
                    "What is the repository " + fullRepo + " about, and what changed in its latest commit?",
                    List.of(new ToolAccess(github, grant, holder, new ToolCredential(token)))));
        }

        List<ClaimDraft> cited = answer.claims().stream()
                .filter(c -> c.sources().stream().anyMatch(s -> "tool".equals(s.get("type"))))
                .toList();
        LiveReport report = new LiveReport("agent with GitHub", key, token);
        report.line("calls: %s", answer.toolCalls().stream()
                .map(c -> c.tool() + "=" + c.outcome() + (c.truncated() ? " (cut from " + c.outputChars() + ")" : ""))
                .toList());
        report.line("declined: %s%s; claims: %d, citing tools: %d, their labels: %s", answer.declined(),
                answer.declined() ? " (" + answer.text() + ")" : "", answer.claims().size(), cited.size(),
                cited.stream().map(ClaimDraft::label).distinct().toList());
        report.line("usage: %s", answer.usage());
        report.print();

        assertThat(answer.toolCalls()).as("the agent used the tools").isNotEmpty();
        assertThat(answer.toolCalls()).filteredOn(c -> c.outcome() != ToolCallRecord.Outcome.REFUSED)
                .allSatisfy(c -> {
                    assertThat(c.arguments()).containsEntry("owner", owner).containsEntry("repo", repo);
                    assertThat(c.fetchedAsUserId()).isEqualTo(holder);
                });
        assertThat(answer.declined()).as("the agent answered, with valid evidence").isFalse();
        assertThat(cited).as("claims built on what it read cite it").isNotEmpty()
                .allSatisfy(c -> assertThat(c.label()).isEqualTo(SensitivityLabel.CONFIDENTIAL));
    }

    private static String env(String name, String fallback) {
        String value = System.getenv(name);
        return value == null || value.isBlank() ? fallback : value;
    }
}
