package com.orgask.app;

import static org.assertj.core.api.Assertions.assertThat;

import com.orgask.llm.LlmClient;
import com.orgask.llm.LlmEndpoint;
import com.orgask.llm.LlmException;
import com.orgask.llm.LlmRequest;
import com.orgask.llm.LlmResult;
import com.orgask.llm.TokenUsage;
import com.orgask.orchestration.charters.Edit;
import com.orgask.orchestration.charters.Suggestion;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** The {@code charters} commands with a stand-in for the model; no database and no server. */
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

    private static final Map<String, Object> SUGGESTION = Map.of("problem", 1, "topic", "costs", "owner", "Sales", "edits",
            List.of(Map.of("position", "Sales", "part", "answers", "remove", "", "add", "what things cost")));

    private final List<LlmRequest> requests = Collections.synchronizedList(new ArrayList<>());
    private final List<String> urls = new ArrayList<>();
    private LlmException failure;
    private String printed;
    private String messages;
    private List<Map<String, Object>> suggestions = List.of();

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
        assertThat(printed).startsWith("Usage: charters estimate | review | suggest");
    }

    @Test
    void suggestReviewsTestsAndEndsWithACodeForThePick() {
        suggestions = List.of(SUGGESTION);

        assertThat(run(FILE, Map.of("MODEL_API_KEY", "k"), "charters", "suggest")).isZero();

        assertThat(printed).containsSubsequence("reached the right position", "1. The charter of Sales doesn't name these topics",
                "1 change you can make.", "Costs: Sales answers. For finding 1.", "+ prices, what things cost", "\nCode: ");
        assertThat(printed.lines().filter(line -> line.startsWith("Code: "))).hasSize(1);
    }

    @Test
    void withoutASuggestionThereIsNoCode() {
        assertThat(run(FILE, Map.of("MODEL_API_KEY", "k"), "charters", "suggest")).isZero();

        assertThat(printed).contains("No change to suggest").doesNotContain("Code:");
    }

    @Test
    void applyPrintsTheFileWithWhatWasPickedAndNothingElse() {
        suggestions = List.of(SUGGESTION);
        run(FILE, Map.of("MODEL_API_KEY", "k"), "charters", "suggest");
        String code = printed.lines().filter(line -> line.startsWith("Code: ")).findFirst().orElseThrow().substring(6);
        requests.clear();

        assertThat(run(FILE, Map.of(), "charters", "apply", code, "all")).isZero();

        assertThat(printed).isEqualTo(FILE.replace("answers: prices\n", "answers: prices, what things cost\n"));
        assertThat(messages).isEqualTo("Changed the charter of Sales.\n");
        assertThat(requests).as("no model needed").isEmpty();
    }

    @Test
    void severalCanBePickedByNumber() {
        String code = SuggestionCode.of(List.of(change("Sales", "costs"), change("Support", "vouchers"), change("Sales", "offers")));

        assertThat(run(FILE, Map.of(), "charters", "apply", code, " 3, 1 ")).isZero();
        assertThat(printed).contains("answers: prices, costs, offers\n").contains("answers: refunds\n");
        assertThat(messages).contains("not together. Review the file again");

        assertThat(run(FILE, Map.of(), "charters", "apply", code, "2")).isZero();
        assertThat(printed).contains("answers: prices\n").contains("answers: refunds, vouchers\n");
        assertThat(messages).doesNotContain("together");

        assertThat(run(FILE, Map.of(), "charters", "apply", code, "ALL")).isZero();
        assertThat(messages).isEqualTo("Changed the charters of Sales, Support.\n");
    }

    @Test
    void allMeansAsManyAsFitAndNumbersMeanExactlyThose() {
        Suggestion one = new Suggestion(1, "t", "Sales", List.of(new Edit("Sales", Edit.Part.ANSWERS, "prices", "costs")));
        Suggestion other = new Suggestion(1, "t", "Sales", List.of(new Edit("Sales", Edit.Part.ANSWERS, "prices", "offers")));
        String code = SuggestionCode.of(List.of(one, other, change("Support", "vouchers")));

        assertThat(run(FILE, Map.of(), "charters", "apply", code, "all")).isZero();
        assertThat(printed).contains("answers: costs\n").contains("answers: refunds, vouchers\n");
        assertThat(messages).contains("Left out 2: it changes the same words as one before it.").doesNotContain("not together");

        assertThat(run(FILE, Map.of(), "charters", "apply", code, "1 2")).isEqualTo(1);
        assertThat(printed).isEmpty();
        assertThat(messages).contains("1 2 don't fit together");
    }

    @Test
    void aPickThatIsNotOnTheListPrintsNoFile() {
        String code = SuggestionCode.of(List.of(change("Sales", "costs")));

        for (String pick : List.of("2", "0", "yes", "1 2", "")) {
            assertThat(run(FILE, Map.of(), "charters", "apply", code, pick)).as(pick).isEqualTo(2);
            assertThat(printed).isEmpty();
            assertThat(messages).startsWith("Pick  all  or numbers");
        }
        assertThat(run(FILE, Map.of(), "charters", "apply", "nonsense!", "all")).isEqualTo(2);
    }

    @Test
    void whatNoLongerFitsPrintsNoFile() {
        Suggestion gone = new Suggestion(1, "t", "Sales", List.of(new Edit("Sales", Edit.Part.ANSWERS, "discounts", "")));

        assertThat(run(FILE, Map.of(), "charters", "apply", SuggestionCode.of(List.of(gone)), "all")).isEqualTo(1);
        assertThat(printed).isEmpty();
        assertThat(messages).contains("the file has changed since");

        assertThat(run(FILE.replace("held by: sam", "held by: bob"), Map.of(), "charters", "apply",
                SuggestionCode.of(List.of(change("Sales", "costs"))), "all")).isEqualTo(1);
        assertThat(printed).isEmpty();
        assertThat(messages).contains("line 16: bob isn't one of the people");
    }

    @Test
    void aFileThatIsNotUtf8IsLeftAlone() {
        byte[] latin = FILE.getBytes(StandardCharsets.ISO_8859_1);

        assertThat(run(latin, Map.of(), "charters", "apply", SuggestionCode.of(List.of(change("Sales", "costs"))), "all")).isEqualTo(1);

        assertThat(printed).isEmpty();
        assertThat(messages).contains("isn't in UTF-8");
    }

    private static Suggestion change(String title, String add) {
        return new Suggestion(1, "t", title, List.of(new Edit(title, Edit.Part.ANSWERS, "", add)));
    }

    private int run(String yaml, Map<String, String> environment, String... args) {
        return run(yaml.getBytes(StandardCharsets.UTF_8), environment, args);
    }

    private int run(byte[] file, Map<String, String> environment, String... args) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ByteArrayOutputStream said = new ByteArrayOutputStream();
        int exit = ChartersCommand.run(List.of(args), new ByteArrayInputStream(file), new PrintStream(out, true, StandardCharsets.UTF_8),
                new PrintStream(said, true, StandardCharsets.UTF_8), environment::get, this::model);
        printed = out.toString(StandardCharsets.UTF_8);
        messages = said.toString(StandardCharsets.UTF_8);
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
                case "routing_decision" -> request.input().contains("<question>Is it expensive?") && request.input().contains("what things cost")
                        ? to("Sales", request) : request.input().matches("(?s).*<question>(What does it cost|Is it expensive).*") ? Map.of("action", "decline", "targets", List.of(), "reason", "r", "notAsked", List.of())
                        : to("Support", request);
                case "has_answer" -> Map.of("hasAnswer", false);
                case "contradictions" -> Map.of("contradictions", List.of());
                case "charter_suggestions" -> Map.of("suggestions", suggestions);
                case "topic_questions" -> Map.of("questions", List.of("Is it expensive?"));
                default -> throw new AssertionError(request.output().name());
            }, request.model(), new TokenUsage(100, 10, 0));
        };
    }

    private static Map<String, Object> to(String title, LlmRequest request) {
        return Map.of("action", "delegate", "reason", "r", "notAsked", List.of(), "targets", List.of(Map.of("nodeId",
                request.input().replaceAll("(?s).*<report id=\"([^\"]+)\" title=\"" + title + "\".*", "$1"), "question", "How long?")));
    }
}
