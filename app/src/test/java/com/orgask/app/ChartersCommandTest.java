package com.orgask.app;

import static org.assertj.core.api.Assertions.assertThat;

import com.orgask.llm.LlmClient;
import com.orgask.llm.LlmEndpoint;
import com.orgask.llm.LlmException;
import com.orgask.llm.LlmRequest;
import com.orgask.llm.LlmResult;
import com.orgask.llm.TokenUsage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** {@code charters estimate} and {@code charters review} with a stand-in for the model; no database and no server. */
class ChartersCommandTest {

    private static final String FILE = """
            company: Acme
            people:
              zoe: { name: Zoë, email: zoe@acme.test }
              sam: { name: Sam, email: sam@acme.test }
            model:
              url: https://llm.acme.test/v1
              key: env:MODEL_API_KEY
              agents: big-model
              routing: small-model
            org:
              title: Geschäftsführung
              held by: zoe
              answers: strategy
              reports:
                - title: Sales
                  held by: sam
                  answers: prices
                  leaves to others: launches (Zoë)
                - title: Support
                  answered by: agent
                  answers: refunds
                  knows: Refunds take 14 days.
            """;

    private final List<LlmRequest> requests = Collections.synchronizedList(new ArrayList<>());
    private final List<String> urls = new ArrayList<>();
    private LlmException failure;
    private String printed;

    @Test
    void theEstimateAsksNoModel() {
        assertThat(run(FILE, Map.of("MODEL_API_KEY", "k"), "charters", "estimate")).isZero();

        assertThat(printed).startsWith("2 positions, about 6 test questions.").contains("your model provider, llm.acme.test.")
                .contains("calls to small-model");
        assertThat(urls).isEmpty();
        assertThat(requests).isEmpty();
    }

    @Test
    void theReviewUsesTheRoutingModelAndAllThreePartsOfACharter() {
        assertThat(run(FILE, Map.of("MODEL_API_KEY", "k"), "charters", "review")).isZero();

        assertThat(urls).containsExactly("https://llm.acme.test/v1");
        assertThat(requests).isNotEmpty().allMatch(request -> request.model().equals("small-model"));
        assertThat(requests).anyMatch(request -> request.input().contains("title=\"Geschäftsführung\"")
                && request.input().contains("Leaves to others: launches (Zoë)"))
                .anyMatch(request -> request.input().contains("Knows: Refunds take 14 days."));
        assertThat(printed).contains("The charter of Sales doesn't name these topics")
                .contains("The agent of Support can't answer these from its charter.").contains("calls to small-model");
    }

    @Test
    void mistakesInTheFileAreListed() {
        assertThat(run(FILE.replace("held by: sam", "held by: bob"), Map.of(), "charters", "estimate")).isEqualTo(1);

        assertThat(printed).contains("line 16: bob isn't one of the people");
    }

    @Test
    void withoutARoutingModelChartersDecideNothing() {
        assertThat(run(FILE.replace("  routing: small-model\n", ""), Map.of(), "charters", "estimate")).isEqualTo(1);

        assertThat(printed).contains("routing:").contains("asks everyone");
    }

    @Test
    void aMissingKeyIsNamedBeforeAnybodySaysYes() {
        assertThat(run(FILE, Map.of(), "charters", "estimate")).isEqualTo(1);

        assertThat(printed).isEqualTo("MODEL_API_KEY isn't set. Add it to .env, or change  key:  in the file.\n");
        assertThat(requests).isEmpty();
    }

    @Test
    void aFailingProviderIsAnErrorAndNotAResult() {
        failure = new LlmException(LlmException.Kind.PERMANENT, "HTTP 401");

        assertThat(run(FILE, Map.of("MODEL_API_KEY", "k"), "charters", "review")).isEqualTo(1);

        assertThat(printed).contains("HTTP 401").doesNotContain("reached the right position").doesNotContain("\tat ");
    }

    @Test
    void anythingElseExplainsItself() {
        assertThat(run(FILE, Map.of(), "charters")).isEqualTo(2);
        assertThat(printed).startsWith("Usage: charters estimate");
    }

    private int run(String yaml, Map<String, String> environment, String... args) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        int exit = ChartersCommand.run(List.of(args), new ByteArrayInputStream(yaml.getBytes(StandardCharsets.UTF_8)),
                new PrintStream(out, true, StandardCharsets.UTF_8), environment::get, this::model);
        printed = out.toString(StandardCharsets.UTF_8);
        return exit;
    }

    private LlmClient model(LlmEndpoint endpoint) {
        urls.add(endpoint.baseUrl());
        return request -> {
            requests.add(request);
            if (failure != null) {
                throw failure;
            }
            return new LlmResult(switch (request.output().name()) {
                case "test_questions" -> Map.of("questions", List.of(
                        request.input().contains("title=\"Sales\"") ? "What does it cost?" : "How long does a refund take?"));
                case "routing_decision" -> request.input().contains("<question>What does it cost?")
                        ? Map.of("action", "decline", "targets", List.of(), "reason", "r", "notAsked", List.of())
                        : Map.of("action", "delegate", "reason", "r", "notAsked", List.of(), "targets", List.of(Map.of(
                                "nodeId", request.input().replaceAll("(?s).*<report id=\"([^\"]+)\" title=\"Support\".*", "$1"),
                                "question", "How long?")));
                case "has_answer" -> Map.of("hasAnswer", false);
                case "contradictions" -> Map.of("contradictions", List.of());
                default -> throw new AssertionError(request.output().name());
            }, request.model(), new TokenUsage(100, 10, 0));
        };
    }
}
