package com.orgask.orchestration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.orgask.core.SensitivityLabel;
import com.orgask.graph.BindingKind;
import com.orgask.graph.GraphNode;
import com.orgask.graph.NodeBinding;
import com.orgask.llm.ApiKey;
import com.orgask.llm.LlmEndpoint;
import com.orgask.llm.OpenAiCompatibleLlmClient;
import com.orgask.orchestration.agents.AgentAnswer;
import com.orgask.orchestration.aggregation.AggregatedAnswer;
import com.orgask.orchestration.aggregation.Aggregation;
import com.orgask.orchestration.aggregation.Aggregator;
import com.orgask.orchestration.aggregation.ChildResult;
import com.orgask.orchestration.aggregation.Conflict;
import com.orgask.orchestration.aggregation.LlmAggregator;
import com.orgask.orchestration.agents.AgentRequest;
import com.orgask.orchestration.agents.LlmAgentAnswerer;
import com.orgask.orchestration.models.ProviderConfig;
import com.orgask.orchestration.routing.LlmRouter;
import com.orgask.orchestration.routing.Routed;
import com.orgask.orchestration.routing.RoutingContext;
import com.orgask.orchestration.routing.RoutingDecision;
import com.orgask.orchestration.routing.RuleBasedRouter;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/**
 * ADR-0019 acceptance criterion 15 (and ADR-0021's aggregation): the real prompts and schemas against a real OpenAI-compatible API (by default
 * Meta's). Opt-in only, because it costs money and needs a key: runs when {@code ORGASK_LIVE_LLM=true} and
 * {@code MODEL_API_KEY} is set, and is <b>skipped</b> otherwise. CI never sets these.
 *
 * <p>Optional: {@code ORGASK_LIVE_LLM_BASE_URL} (default {@code https://api.meta.ai/v1}),
 * {@code ORGASK_LIVE_LLM_ROUTER_MODEL} (default {@code muse-ember-1.1}), {@code ORGASK_LIVE_LLM_AGENT_MODEL}
 * (default {@code muse-spark-1.3}).
 */
@Timeout(300)
class LlmLiveIT {

    private static final UUID GRAPH = UUID.randomUUID();
    private static OpenAiCompatibleLlmClient client;

    @BeforeAll
    static void connect() {
        assumeTrue("true".equals(System.getenv("ORGASK_LIVE_LLM")), "set ORGASK_LIVE_LLM=true to call a real model");
        String key = System.getenv("MODEL_API_KEY");
        assumeTrue(key != null && !key.isBlank(), "set MODEL_API_KEY");
        client = new OpenAiCompatibleLlmClient(new LlmEndpoint(env("ORGASK_LIVE_LLM_BASE_URL", "https://api.meta.ai/v1"),
                new ApiKey(key)), Duration.ofSeconds(120), 1);
    }

    @AfterAll
    static void close() {
        if (client != null) {
            client.close();
        }
    }

    @Test
    void theRouterModelChoosesReportsAndWritesSubQuestions() {
        GraphNode vp = node("VP Engineering");
        GraphNode backend = node("Backend lead");
        GraphNode frontend = node("Frontend lead");
        GraphNode recruiting = node("Engineering recruiter");
        RoutingContext context = new RoutingContext("Are the payment APIs ready for Friday's launch?",
                "Are the payment APIs ready for Friday's launch?", vp,
                new NodeBinding(BindingKind.HUMAN, 0, Optional.empty(), Optional.empty(), Optional.empty()),
                Optional.of(UUID.randomUUID()), List.of(backend, frontend, recruiting), 0, 4, 8, UUID.randomUUID(),
                Map.of(vp.id(), "Runs engineering: delivery, architecture, hiring.",
                        backend.id(), "Owns the payment APIs, databases and on-call.",
                        frontend.id(), "Owns the web app and design system.",
                        recruiting.id(), "Hires engineers: pipeline, interviews, offers."));

        Routed routed = new LlmRouter(client, env("ORGASK_LIVE_LLM_ROUTER_MODEL", "muse-ember-1.1"), new RuleBasedRouter())
                .route(context);

        System.out.printf("router: %s / %s / %s%n  %s%n", routed.router(), routed.model().orElse("-"), routed.usage(),
                routed.decision());
        assertThat(routed.router()).as("the model's choice parsed and passed validation").isEqualTo(Routed.LLM);
        assertThat(routed.usage().inputTokens()).isPositive();
        if (routed.decision() instanceof RoutingDecision.Delegate delegate) {
            assertThat(delegate.targets()).extracting(RoutingDecision.Target::nodeId).contains(backend.id())
                    .doesNotContain(recruiting.id());
        }
    }

    @Test
    void theAgentModelAnswersFromItsCharterWithClaims() {
        ProviderConfig provider = new ProviderConfig(UUID.randomUUID(), "live", ProviderConfig.OPENAI_COMPATIBLE,
                Optional.of("unused"), "env:MODEL_API_KEY", Optional.of(env("ORGASK_LIVE_LLM_AGENT_MODEL", "muse-spark-1.3")),
                Optional.empty());
        AgentRequest request = new AgentRequest(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(),
                "Backend on-call bot", Optional.of("""
                        Answers questions about backend on-call. This week (8-14 Dec) the primary on-call is Alice and \
                        the secondary is Bob. Escalation: page the backend lead after 15 minutes."""),
                Optional.empty(), Optional.of(provider), "Who is the primary on-call this week?");

        AgentAnswer answer = new LlmAgentAnswerer(p -> client).answer(request);

        System.out.printf("agent: declined=%s confidence=%s model=%s usage=%s%n  %s%n  claims=%s%n", answer.declined(),
                answer.confidence(), answer.model(), answer.usage(), answer.text(), answer.claims());
        assertThat(answer.text()).as("the model answered in the schema").doesNotStartWith("agent unavailable");
        assertThat(answer.declined()).isFalse();
        assertThat(answer.text()).containsIgnoringCase("alice");
        assertThat(answer.usage().inputTokens()).isPositive();
    }

    @Test
    void theRouterModelMergesAnswersIntoCitedClaims() {
        // ADR-0021: three teams, five claims, one disagreement (QA vs backend on load testing).
        StoredClaim ui = claim("The checkout UI is done and tested", SensitivityLabel.INTERNAL, List.of());
        StoredClaim api = claim("The payment API passed load testing on 9 Dec", SensitivityLabel.INTERNAL, List.of());
        StoredClaim onCall = claim("Alice is primary on-call this week, Bob secondary", SensitivityLabel.CONFIDENTIAL,
                List.of("hr"));
        StoredClaim blockers = claim("Two launch blockers are open: a refund rounding bug and a flaky payment test",
                SensitivityLabel.INTERNAL, List.of());
        StoredClaim loadFail = claim("The payment API failed the last load test at 2x traffic",
                SensitivityLabel.INTERNAL, List.of());
        List<ChildResult> children = List.of(
                new ChildResult("Frontend lead", "answer", Optional.of("UI done."), List.of(ui)),
                new ChildResult("Backend on-call bot", "answer", Optional.of("API ready."), List.of(api, onCall)),
                new ChildResult("QA lead", "answer", Optional.of("Not ready."), List.of(blockers, loadFail)),
                new ChildResult("VP Sales", "timed_out", Optional.empty(), List.of()));
        LlmAggregator aggregator = new LlmAggregator(client, env("ORGASK_LIVE_LLM_ROUTER_MODEL", "muse-ember-1.1"),
                new Aggregator());

        List<String> outcomes = new ArrayList<>();
        for (int run = 1; run <= 3; run++) {
            Aggregation aggregation = aggregator.aggregate("Is the launch on track for Friday?", children);
            AggregatedAnswer answer = aggregation.answer();
            System.out.printf("aggregation run %d: %s %s model=%s usage=%s%n%s%n  claims=%s%n  conflicts=%s%n%n", run,
                    aggregation.aggregator(), aggregation.fallback().orElse(""), aggregation.model().orElse("-"),
                    aggregation.usage().map(Object::toString).orElse("-"), answer.text(),
                    answer.claims().stream()
                            .map(c -> c.label().dbValue() + c.categories() + " cites " + c.derivedFrom().size())
                            .toList(),
                    answer.conflicts());
            // ADR-0022: the two sides of the load-test disagreement stay separate claims, and the conflict is rated.
            Set<Integer> conflictIndexes = answer.conflicts().stream().map(Conflict::claimIndex)
                    .collect(Collectors.toSet());
            boolean bothSidesMerged = IntStream.range(0, answer.claims().size())
                    .filter(i -> !conflictIndexes.contains(i))
                    .anyMatch(i -> answer.claims().get(i).derivedFrom().containsAll(List.of(api.id(), loadFail.id())));
            outcomes.add(aggregation.aggregator() + aggregation.fallback().map(why -> " (" + why + ")").orElse("")
                    + (answer.conflicts().isEmpty() ? " no conflict" : "")
                    + (bothSidesMerged ? " both sides merged into one claim" : ""));
        }
        assertThat(outcomes).as("every run used the model's claims, found the conflict and kept its sides apart")
                .containsOnly("llm");
    }

    private static StoredClaim claim(String text, SensitivityLabel label, List<String> categories) {
        return new StoredClaim(UUID.randomUUID(), text, label, categories);
    }

    private static GraphNode node(String title) {
        return new GraphNode(UUID.randomUUID(), GRAPH, null, title, true);
    }

    private static String env(String name, String fallback) {
        String value = System.getenv(name);
        return value == null || value.isBlank() ? fallback : value;
    }
}
