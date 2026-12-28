package com.orgask.orchestration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.orgask.llm.ApiKey;
import com.orgask.llm.LlmEndpoint;
import com.orgask.llm.OpenAiCompatibleLlmClient;
import com.orgask.llm.ReasoningEffort;
import com.orgask.llm.TokenUsage;
import com.orgask.orchestration.agents.AgentAnswer;
import com.orgask.orchestration.agents.AgentRequest;
import com.orgask.orchestration.agents.LlmAgentAnswerer;
import com.orgask.orchestration.models.ProviderConfig;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/**
 * #30: what an agent's answer from its charter costs and how long it takes at low versus medium reasoning effort, on
 * OrgAsk's own org, through the real prompts and schema. A measurement, not a check of behaviour: it writes
 * {@code build/reports/agent-effort.md} with both answers side by side, for a person to compare.
 *
 * <p>Opt-in, because it costs money (about 10 cents) and needs a key: runs when {@code ORGASK_LIVE_LLM=true},
 * {@code MODEL_API_KEY} is set and {@code ORGASK_LIVE_CHARTERS} points at a SQL file with {@code set_charter} or
 * {@code add_node} calls (the dogfood {@code org.sql}); <b>skipped</b> otherwise. Optional: {@code ORGASK_LIVE_LLM_BASE_URL},
 * {@code ORGASK_LIVE_LLM_AGENT_MODEL} (default {@code muse-spark-1.3}).
 */
@Timeout(1800)
class AgentEffortLiveIT {

    /** Meta's list prices for Muse Spark, USD per million tokens; reasoning is billed as output. */
    private static final double INPUT_PRICE = 1.25;
    private static final double OUTPUT_PRICE = 4.25;

    /** Two questions per agent: one its charter answers, one at or past its edge. */
    private static final Map<String, List<String>> QUESTIONS = new LinkedHashMap<>();

    static {
        QUESTIONS.put("Story & use cases", List.of("Who is OrgAsk for?",
                "Can we say OrgAsk is SOC 2 compliant?"));
        QUESTIONS.put("Content & community", List.of("What should we publish first?",
                "Is the README ready for a launch post?"));
        QUESTIONS.put("Design partners", List.of("What stops a company from trying OrgAsk without our help?",
                "Which companies are trying OrgAsk right now?"));
        QUESTIONS.put("Routing & answers", List.of("How does OrgAsk decide whom to ask?",
                "Can an agent read our GitHub issues?"));
        QUESTIONS.put("Trust & privacy", List.of("Can a manager see every question their team was asked?",
                "Is there a login?"));
        QUESTIONS.put("Setup & channels", List.of("How long does it take to set up OrgAsk?",
                "Does OrgAsk work in Microsoft Teams?"));
        QUESTIONS.put("Roadmap & releases", List.of("What is being built next?",
                "When will Teams support ship?"));
    }

    @Test
    void lowAndMediumEffortSideBySide() throws IOException {
        assumeTrue("true".equals(System.getenv("ORGASK_LIVE_LLM")), "set ORGASK_LIVE_LLM=true to call a real model");
        String key = System.getenv("MODEL_API_KEY");
        assumeTrue(key != null && !key.isBlank(), "set MODEL_API_KEY");
        String charterFile = System.getenv("ORGASK_LIVE_CHARTERS");
        assumeTrue(charterFile != null && Files.isReadable(Path.of(charterFile)), "set ORGASK_LIVE_CHARTERS");
        Map<String, String> charters = charters(Files.readString(Path.of(charterFile)));
        String model = env("ORGASK_LIVE_LLM_AGENT_MODEL", "muse-spark-1.3");
        ProviderConfig provider = new ProviderConfig(UUID.randomUUID(), "live", "openai_compatible",
                Optional.of(env("ORGASK_LIVE_LLM_BASE_URL", "https://api.meta.ai/v1")), "env:MODEL_API_KEY",
                Optional.of(model), Optional.empty());

        StringBuilder report = new StringBuilder("# Agent answers: low vs medium reasoning effort (#30)\n\n")
                .append("Model `").append(model).append("`, prices $").append(INPUT_PRICE).append(" / $")
                .append(OUTPUT_PRICE).append(" per million input / output tokens (reasoning billed as output).\n\n")
                .append("| Node | Question | Effort | Answered | Claims | Input | Output | Reasoning | Cents | Seconds |\n")
                .append("|---|---|---|---|---|---|---|---|---|---|\n");
        StringBuilder answers = new StringBuilder("\n## Answers\n");
        Map<ReasoningEffort, double[]> totals = new LinkedHashMap<>();   // cents, seconds, answered
        try (OpenAiCompatibleLlmClient client = new OpenAiCompatibleLlmClient(new LlmEndpoint(
                provider.baseUrl().orElseThrow(), new ApiKey(key)), Duration.ofSeconds(120), 1)) {
            LlmAgentAnswerer answerer = new LlmAgentAnswerer(p -> client);
            for (Map.Entry<String, List<String>> node : QUESTIONS.entrySet()) {
                String charter = charters.get(node.getKey());
                assertThat(charter).as("charter of " + node.getKey()).isNotNull();
                for (String question : node.getValue()) {
                    answers.append("\n### ").append(node.getKey()).append(": ").append(question).append('\n');
                    for (ReasoningEffort effort : List.of(ReasoningEffort.LOW, ReasoningEffort.MEDIUM)) {
                        AgentRequest request = new AgentRequest(UUID.randomUUID(), UUID.randomUUID(),
                                UUID.randomUUID(), UUID.randomUUID(), node.getKey(), Optional.of(charter),
                                Optional.of(model), Optional.of(provider), question).withEffort(effort);
                        long start = System.nanoTime();
                        AgentAnswer answer = answerer.answer(request);
                        double seconds = (System.nanoTime() - start) / 1e9;
                        TokenUsage usage = answer.usage();
                        double cents = (usage.inputTokens() * INPUT_PRICE + usage.outputTokens() * OUTPUT_PRICE)
                                / 1e6 * 100;
                        double[] total = totals.computeIfAbsent(effort, e -> new double[3]);
                        total[0] += cents;
                        total[1] += seconds;
                        total[2] += answer.declined() ? 0 : 1;
                        report.append(String.format(Locale.ROOT, "| %s | %s | %s | %s | %d | %d | %d | %d | %.2f | %.1f |%n",
                                node.getKey(), question, effort.wireValue(), answer.declined() ? "no" : answer.kind(),
                                answer.claims().size(), usage.inputTokens(), usage.outputTokens(),
                                usage.reasoningTokens(), cents, seconds));
                        answers.append("\n**").append(effort.wireValue()).append(":** ")
                                .append(answer.text().replace("\n", " ")).append('\n');
                        if (!answer.gaps().isEmpty()) {
                            answers.append("Gaps: ").append(answer.gaps()).append('\n');
                        }
                    }
                }
            }
        }
        report.append("\n| Effort | Answered | Total cents | Total seconds |\n|---|---|---|---|\n");
        totals.forEach((effort, t) -> report.append(String.format(Locale.ROOT, "| %s | %d/14 | %.2f | %.0f |%n",
                effort.wireValue(), (int) t[2], t[0], t[1])));
        Path out = Path.of("build/reports/agent-effort.md");
        Files.createDirectories(out.getParent());
        Files.writeString(out, report.append(answers).toString());
        assertThat(totals).containsKeys(ReasoningEffort.LOW, ReasoningEffort.MEDIUM);
    }

    /**
     * Charters from {@code set_charter('Title', 'text')} and {@code add_node('Title', 'Parent', 'text', …)} calls, with
     * SQL's doubled quotes undone.
     */
    private static Map<String, String> charters(String sql) {
        Map<String, String> charters = new LinkedHashMap<>();
        Matcher m = Pattern.compile("(?:set_charter\\('((?:[^']|'')*)'|add_node\\('((?:[^']|'')*)',\\s*'(?:[^']|'')*')"
                + ",\\s*'((?:[^']|'')*)'").matcher(sql);
        while (m.find()) {
            String title = m.group(1) != null ? m.group(1) : m.group(2);
            charters.put(title.replace("''", "'"), m.group(3).replace("''", "'"));
        }
        return charters;
    }

    private static String env(String name, String fallback) {
        String value = System.getenv(name);
        return value == null || value.isBlank() ? fallback : value;
    }
}
