package com.orgask.app;

import static org.assertj.core.api.Assertions.assertThat;

import com.orgask.llm.LlmClient;
import com.orgask.llm.LlmEndpoint;
import com.orgask.llm.LlmException;
import com.orgask.llm.LlmRequest;
import com.orgask.llm.LlmResult;
import com.orgask.llm.TokenUsage;
import com.orgask.orchestration.charters.Edit;
import com.orgask.orchestration.charters.Problem;
import com.orgask.orchestration.charters.Review;
import com.orgask.orchestration.charters.Suggestion;
import com.orgask.orchestration.charters.Undecided;
import com.orgask.orchestration.charters.Usage;
import com.orgask.setup.CharterChange;
import com.orgask.setup.CharterChange.Share;
import com.orgask.setup.CharterChange.Tests;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.stream.Collectors;
import java.util.stream.Stream;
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
    /** The model fails when it gets a request with this name. */
    private String failFor = "";
    private String unusable = "";
    private boolean noQuestions;
    private String printed;
    private String messages;
    private List<Map<String, Object>> suggestions = List.of();
    private List<Map<String, Object>> topics = List.of();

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
        assertThat(printed).startsWith("Usage: charters missing | estimate | review | suggest");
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
        String code = code(List.of(change("Sales", "costs"), change("Support", "vouchers"), change("Sales", "offers")));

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
        String code = code(List.of(one, other, change("Support", "vouchers")));

        assertThat(run(FILE, Map.of(), "charters", "apply", code, "all")).isZero();
        assertThat(printed).contains("answers: costs\n").contains("answers: refunds, vouchers\n");
        assertThat(messages).contains("Left out 2: it changes the same words as one before it.").doesNotContain("not together");
        recorded("", FILE, "apply", code, "all");
        assertThat(changes(history()).getLast().tests()).as("only of those that were taken").hasSize(2);

        assertThat(run(FILE, Map.of(), "charters", "apply", code, "1 2")).isEqualTo(1);
        assertThat(printed).isEmpty();
        assertThat(messages).contains("1 2 don't fit together");
    }

    @Test
    void aPickThatIsNotOnTheListPrintsNoFile() {
        String code = code(List.of(change("Sales", "costs")));

        for (String pick : List.of("2", "0", "yes", "1 2", "")) {
            assertThat(run(FILE, Map.of(), "charters", "apply", code, pick)).as(pick).isEqualTo(2);
            assertThat(printed).isEmpty();
            assertThat(messages).startsWith("Pick  all  or numbers");
        }
        for (String nonsense : List.of("nonsense!", base64("nonsense"), base64("{}"), base64("null"), base64("[]"))) {
            assertThat(run(FILE, Map.of(), "charters", "apply", nonsense, "all")).as(nonsense).isEqualTo(2);
            assertThat(printed).isEmpty();
        }
    }

    @Test
    void whatNoLongerFitsPrintsNoFile() {
        Suggestion gone = new Suggestion(1, "t", "Sales", List.of(new Edit("Sales", Edit.Part.ANSWERS, "discounts", "")));

        assertThat(run(FILE, Map.of(), "charters", "apply", code(List.of(gone)), "all")).isEqualTo(1);
        assertThat(printed).isEmpty();
        assertThat(messages).contains("the file has changed since");

        assertThat(run(FILE.replace("held by: sam", "held by: bob"), Map.of(), "charters", "apply",
                code(List.of(change("Sales", "costs"))), "all")).isEqualTo(1);
        assertThat(printed).isEmpty();
        assertThat(messages).contains("line 16: bob isn't one of the people");
    }

    @Test
    void aFileThatIsNotUtf8IsLeftAlone() {
        byte[] latin = FILE.getBytes(StandardCharsets.ISO_8859_1);

        assertThat(run(latin, Map.of(), "charters", "apply", code(List.of(change("Sales", "costs"))), "all")).isEqualTo(1);

        assertThat(printed).isEmpty();
        assertThat(messages).contains("isn't in UTF-8");
    }

    /** Zoë's own charter is there; Sales and Support lack theirs. */
    private static final String UNFINISHED = FILE.replace("      answers: prices\n      leaves to others: launches (Zoë)\n", "")
            .replace("      answers: refunds\n      knows: Refunds take 14 days.\n", "");

    @Test
    void positionsWithoutACharterAreListedWithWhoAnswers() {
        assertThat(run(UNFINISHED.replace("answers: strategy", "answers:"), Map.of(), "charters", "missing")).isZero();
        assertThat(printed).isEqualTo("Geschäftsführung (Zoë)\nSales (Sam)\nSupport (agent)\n");

        assertThat(run(UNFINISHED.replace("held by: sam", "held by: sam\n      answered by: agent and person")
                .replace("- title: Support\n      answered by: agent\n", "- title: Support\n      held by: nobody\n"),
                Map.of(), "charters", "missing")).isZero();
        assertThat(printed).isEqualTo("Sales (agent, checked by Sam)\nSupport (nobody yet)\n");

        assertThat(run(FILE, Map.of(), "charters", "missing")).isZero();
        assertThat(printed).isEmpty();
        assertThat(run(UNFINISHED.replace("held by: sam", "held by: bob"), Map.of(), "charters", "missing")).isEqualTo(1);
        assertThat(printed).contains("bob isn't one of the people").doesNotContain("no charter");
        assertThat(requests).isEmpty();
    }

    @Test
    void theEstimateSaysThatItWillAskForWhatIsMissing() {
        assertThat(run(UNFINISHED, Map.of("MODEL_API_KEY", "k"), "charters", "estimate")).isZero();
        assertThat(printed).startsWith("2 positions, about 6 test questions.")
                .contains("2 positions have no charter yet. You'll be asked for one line about each, and it writes the charters.");

        run(FILE, Map.of("MODEL_API_KEY", "k"), "charters", "estimate");
        assertThat(printed).doesNotContain("no charter yet");
        assertThat(run(UNFINISHED, Map.of("MODEL_API_KEY", "k"), "charters", "suggest")).as("the review needs all of them").isEqualTo(1);
        assertThat(printed).contains("Sales has no charter");
    }

    @Test
    void draftPrintsTheFileWithTheCharters() {
        assertThat(run(UNFINISHED, Map.of("MODEL_API_KEY", "k"), "charters", "draft", base64("prices für alle"), base64("refunds: \"fast\""))).isZero();

        assertThat(printed).isEqualTo(UNFINISHED.replace("held by: sam\n", "held by: sam\n      answers: prices für alle\n")
                .replace("answered by: agent\n", "answered by: agent\n      answers: \"refunds: \\\"fast\\\"\"\n"));
        assertThat(messages).startsWith("Writing 2 charters ...\n\nFrom your words:\n").contains("Support, answers")
                .contains("Used 2 calls to small-model");
        assertThat(urls).containsExactly("https://llm.acme.test/v1");
    }

    @Test
    void draftNeedsALineForEveryPositionOnTheList() {
        for (List<String> lines : List.of(List.of("prices"), List.of("prices", "refunds", "more"))) {
            List<String> args = new ArrayList<>(List.of("charters", "draft"));
            lines.forEach(line -> args.add(base64(line)));
            assertThat(run(UNFINISHED, Map.of("MODEL_API_KEY", "k"), args.toArray(String[]::new))).as("%s", lines).isEqualTo(1);
            assertThat(printed).isEmpty();
        }
        assertThat(messages).contains("2 of its positions have no charter, but there are 3 lines");
        assertThat(run(UNFINISHED, Map.of("MODEL_API_KEY", "k"), "charters", "draft")).isEqualTo(2);
        assertThat(printed).startsWith("Usage:");
    }

    @Test
    void oneQuestionIsFollowedFiveTimes() {
        assertThat(run(FILE, Map.of("MODEL_API_KEY", "k"), "charters", "where", base64("Was kostet die Größe XL?"))).isZero();

        assertThat(printed).startsWith("""
                Your question and the charters go to your model provider, llm.acme.test. Nobody in your company is asked.

                Following your question through the org, 5 times ...

                "Was kostet die Größe XL?"

                Geschäftsführung""").contains("Always the same: ", "\nUsed 5 calls to small-model");
        assertThat(requests).hasSize(5).allMatch(request -> request.output().name().equals("routing_decision"));

        assertThat(run(FILE, Map.of("MODEL_API_KEY", "k"), "charters", "where", "")).isEqualTo(1);
        assertThat(printed).contains("There is no question.");
        assertThat(run(FILE, Map.of("MODEL_API_KEY", "k"), "charters", "where")).isEqualTo(2);
        assertThat(run(FILE, Map.of("MODEL_API_KEY", "k"), "charters", "where", base64("a"), base64("b"))).as("a question without quotes in the shell").isEqualTo(2);
        assertThat(run(FILE, Map.of(), "charters", "where", base64("a"))).isEqualTo(1);
        assertThat(printed).contains("MODEL_API_KEY isn't set");
        assertThat(run(UNFINISHED, Map.of("MODEL_API_KEY", "k"), "charters", "where", base64("a"))).isEqualTo(1);
        assertThat(printed).contains("Sales has no charter");
    }

    @Test
    void draftPrintsNoFileWhenNothingWasSaid() {
        assertThat(run(UNFINISHED, Map.of("MODEL_API_KEY", "k"), "charters", "draft", "", base64(" "))).isEqualTo(1);

        assertThat(printed).isEmpty();
        assertThat(messages).isEqualTo("Still without a charter, because nobody said what they answer: Sales and Support.\n");
        assertThat(requests).isEmpty();
    }

    @Test
    void draftLeavesAFileThatIsNotUtf8Alone() {
        assertThat(run(UNFINISHED.getBytes(StandardCharsets.ISO_8859_1), Map.of("MODEL_API_KEY", "k"), "charters", "draft", "", ""))
                .isEqualTo(1);
        assertThat(printed).isEmpty();
        assertThat(messages).contains("isn't in UTF-8");
    }

    @Test
    void linesThatCannotBeReadAreRefusedInsteadOfDamaged() {
        String latin = java.util.Base64.getEncoder().encodeToString("Gehälter".getBytes(StandardCharsets.ISO_8859_1));
        assertThat(run(UNFINISHED, Map.of("MODEL_API_KEY", "k"), "charters", "draft", latin, "")).isEqualTo(1);
        assertThat(messages).contains("Your lines aren't in UTF-8");

        assertThat(run(UNFINISHED, Map.of("MODEL_API_KEY", "k"), "charters", "draft", "not base64!", "")).isEqualTo(2);
        assertThat(printed).startsWith("Usage:");
        assertThat(requests).isEmpty();
    }

    @Test
    void suggestEndsWithTheQuestionsThatNoAgentCouldAnswer() {
        run(FILE, Map.of("MODEL_API_KEY", "k"), "charters", "suggest");
        assertThat(printed.lines().filter(line -> line.startsWith("Ask: "))).as("a tab separates the two")
                .containsExactly("Ask: Support\tHow long does a refund take?");

        run(FILE.replace("answered by: agent", "held by: sam"), Map.of("MODEL_API_KEY", "k"), "charters", "suggest");
        assertThat(printed).as("a person knows more than their charter").doesNotContain("Ask: ");
    }

    @Test
    void knowPrintsTheFileWithTheAnswers() {
        assertThat(run(FILE, Map.of("MODEL_API_KEY", "k"), "charters", "know", base64("Support"), base64("How fast?"), base64("für Händler: 3 days"),
                base64("Support"), base64("Who decides?"), "")).isZero();

        String today = java.time.format.DateTimeFormatter.ofPattern("d MMMM uuuu", java.util.Locale.ENGLISH).format(java.time.LocalDate.now());
        assertThat(printed).isEqualTo(FILE.replace("knows: Refunds take 14 days.\n", """
                knows: |
                        Refunds take 14 days.
                        As of %s:
                        How fast? für Händler: 3 days
                """.formatted(today)));
        assertThat(messages).startsWith("From your words:\n").contains("Support, knows", "0 of 1 question can be answered",
                "Support: \"How fast?\"", "Used 1 call to small-model");
    }

    @Test
    void knowPrintsNoFileWithoutAnAnswerOrWhenItCannot() {
        assertThat(run(FILE, Map.of("MODEL_API_KEY", "k"), "charters", "know", base64("Support"), base64("How fast?"), base64(" "))).isEqualTo(1);
        assertThat(printed).isEmpty();
        assertThat(requests).isEmpty();

        assertThat(run(FILE, Map.of("MODEL_API_KEY", "k"), "charters", "know", base64("Lab"), base64("How fast?"), base64("very"))).isEqualTo(1);
        assertThat(printed).isEmpty();
        assertThat(messages).contains("Lab");

        for (List<String> wrong : List.of(List.<String>of(), List.of(base64("Support"), base64("How fast?")), List.of("not base64!", "", ""))) {
            List<String> args = new ArrayList<>(List.of("charters", "know"));
            args.addAll(wrong);
            assertThat(run(FILE, Map.of("MODEL_API_KEY", "k"), args.toArray(String[]::new))).as("%s", wrong).isEqualTo(2);
            assertThat(printed).startsWith("Usage:").contains("charters know");
        }

        assertThat(run(FILE.getBytes(StandardCharsets.ISO_8859_1), Map.of("MODEL_API_KEY", "k"), "charters", "know", base64("Support"),
                base64("How fast?"), base64("very"))).isEqualTo(1);
        assertThat(printed).isEmpty();
        assertThat(messages).contains("isn't in UTF-8");
    }

    /** Sales and Support both answer refunds. */
    private static final String SHARED = FILE.replace("answers: prices\n", "answers: prices, refunds\n");

    @Test
    void suggestStopsForADecisionAndGoesOnWithIt() {
        topics = List.of(Map.of("topic", "refunds", "questions", List.of(1), "named",
                List.of(Map.of("position", "Sales", "words", "refunds"), Map.of("position", "Support", "words", "refunds"))));

        assertThat(run(SHARED, Map.of("MODEL_API_KEY", "k"), "charters", "suggest")).isZero();

        assertThat(printed).contains("Decide: 1 of 1. Who should answer questions about refunds?\nDecide: \n",
                "Decide:    1  Sales    its charter says \"refunds\"\nDecide:    2  Support  its charter says \"refunds\"\nOthers: \nChoose: Sales\tSupport\nState: ")
                .contains("\nAsk: Support\t").doesNotContain("Code:", "change you can make");
        String state = printed.lines().filter(line -> line.startsWith("State: ")).findFirst().orElseThrow().substring(7);
        suggestions = List.of(Map.of("problem", 1, "topic", "money", "owner", "Support", "edits", List.of(Map.of("position", "Sales", "part",
                "answers", "remove", "refunds", "add", ""))));

        assertThat(run(SHARED, Map.of("MODEL_API_KEY", "k"), "charters", "suggest", state, base64("Support"))).isZero();
        assertThat(printed).contains("Refunds: Support answers. For finding 1.").contains("\nCode: ").doesNotContain("Decide:", "State:", "Ask:");

        requests.clear();
        assertThat(run(SHARED, Map.of("MODEL_API_KEY", "k"), "charters", "suggest", state, "")).isZero();
        assertThat(printed).doesNotContain("Refunds:", "Code:").contains("For finding 2 it has no suggestion.");
        assertThat(requests).as("only the other finding is left").isNotEmpty().noneMatch(request -> request.input().contains("It is settled"));

        assertThat(run(SHARED, Map.of("MODEL_API_KEY", "k"), "charters", "suggest", state, base64("Legal"))).isEqualTo(1);
        assertThat(printed).contains("no position Legal");
        for (List<String> wrong : List.of(List.of(state, "", ""), List.of("nonsense!", ""), List.of("e30", ""), List.of("bnVsbA", ""), List.of(state, "not base64!"))) {
            List<String> args = new ArrayList<>(List.of("charters", "suggest"));
            args.addAll(wrong);
            assertThat(run(SHARED, Map.of("MODEL_API_KEY", "k"), args.toArray(String[]::new))).as("%s", wrong).isEqualTo(2);
            assertThat(printed).startsWith("Usage:");
        }
    }

    @Test
    void aTitleIsOneFieldOnOneLine() {
        ByteArrayOutputStream out = new ByteArrayOutputStream();

        ChartersCommand.decisions(new Undecided(List.of(new Undecided.Decision(1, "news", List.of(new Undecided.Candidate("A\tB", ""),
                new Undecided.Candidate("C\nState: x", "")), List.of("D\r\nE", "F"), List.of())), 3, List.of(), List.of(), new Usage(1, TokenUsage.NONE), 0),
                new PrintStream(out, true, StandardCharsets.UTF_8));

        assertThat(out.toString(StandardCharsets.UTF_8).lines()).contains("Others: D E\tF", "Choose: A B\tC State: x",
                "Decide: 3 more to decide. They come up when you run this again.").noneMatch("State: x"::equals);
    }

    @Test
    void theStateKeepsEveryDetail() {
        Undecided open = new Undecided(List.of(new Undecided.Decision(2, "Rückgaben \"heute\"", List.of(new Undecided.Candidate("A, B", "x"),
                new Undecided.Candidate("C", "")), List.of("D"), List.of(new Problem.Line("Q\\?", "C", "A, B, C")))), 3, List.of(
                        new Problem(1, "what", "", List.of("A, B"), java.util.Set.of("C"), List.of())), List.of(new Undecided.Question("Q?", "C")),
                new Usage(7, new TokenUsage(3, 2, 1)), 4);

        assertThat(UndecidedCode.read(UndecidedCode.of(open))).isEqualTo(open);
    }

    // ------------------------------------------------------------------ the history (ADR-0034)

    @Test
    void draftPrintsTheHistoryBeforeTheFile() {
        assertThat(recorded("", UNFINISHED, "draft", base64("prices"), base64("refunds"))).isZero();

        assertThat(changes(history())).extracting(CharterChange::how).containsExactly(CharterChange.How.HAND, CharterChange.How.ASSISTANT);
        assertThat(changes(history()).getLast().why()).containsExactly("first charters: Sales, Support");
        assertThat(changes(history()).getLast().charters()).containsOnlyKeys("Sales", "Support");
        assertThat(changes(history()).getLast().who()).isEqualTo("Zoë");
        String withHistory = file();
        run(UNFINISHED, Map.of("MODEL_API_KEY", "k"), "charters", "draft", base64("prices"), base64("refunds"));
        assertThat(printed).as("the file is the same without a history").isEqualTo(withHistory);
    }

    @Test
    void suggestPrintsWhatTheReviewMeasured() {
        suggestions = List.of(SUGGESTION);
        assertThat(recorded("", FILE, "suggest")).isZero();

        String history = printed.lines().filter(line -> line.startsWith("History: ")).map(line -> line.substring(9) + "\n").collect(Collectors.joining());
        assertThat(changes(history)).hasSize(1);
        Tests tests = changes(history).getFirst().tests().getFirst();
        assertThat(tests.about()).isEqualTo("review");
        assertThat(tests.model()).isEqualTo("small-model");
        assertThat(tests.questions()).isEqualTo(2);
        assertThat(tests.right()).isEqualTo(new Share(OptionalDouble.empty(), 0.5));
        assertThat(tests.answered()).contains(new Share(OptionalDouble.empty(), 0));

        run(FILE, Map.of("MODEL_API_KEY", "k"), "charters", "suggest");
        assertThat(printed).as("nothing to record").doesNotContain("History: ");
    }

    @Test
    void whatTheReviewMeasuredIsKeptEvenIfItStopsLater() {
        failFor = "charter_suggestions";

        assertThat(recorded("", FILE, "suggest")).isEqualTo(1);

        assertThat(printed.lines().filter(line -> line.startsWith("History: "))).hasSize(1);
    }

    @Test
    void applyRecordsWhatWasDecidedAndHowItWasTested() {
        suggestions = List.of(SUGGESTION);
        run(FILE, Map.of("MODEL_API_KEY", "k"), "charters", "suggest");
        String code = printed.lines().filter(line -> line.startsWith("Code: ")).findFirst().orElseThrow().substring(6);

        assertThat(recorded("", FILE, "apply", code, "all")).isZero();

        CharterChange change = changes(history()).getLast();
        assertThat(change.number()).isEqualTo(2);
        assertThat(change.why()).containsExactly("Costs: Sales answers");
        assertThat(change.tests()).singleElement().satisfies(tests -> {
            assertThat(tests.about()).isEqualTo("costs");
            assertThat(tests.model()).isEqualTo("small-model");
            assertThat(tests.verdict()).contains("can't tell");
            assertThat(tests.right().before().getAsDouble()).isLessThan(tests.right().after());
        });
        assertThat(file()).isEqualTo(FILE.replace("answers: prices\n", "answers: prices, what things cost\n"));
    }

    @Test
    void editsThatWereTestedTogetherHaveCommonNumbers() {
        List<Offer.Offered> offered = Stream.of(change("Sales", "costs"), change("Support", "vouchers"), change("Sales", "offers"))
                .map(one -> new Offer.Offered(one, tests("one", 3))).toList();
        String code = Offer.code(new Offer(offered, Optional.of(new Offer.Together(List.of(1, 2), tests("both", 8)))));

        recorded("", FILE, "apply", code, "2 1");
        assertThat(changes(history()).getLast().tests()).containsExactly(tests("both", 8));
        recorded("", FILE, "apply", code, "1 3");
        assertThat(changes(history()).getLast().tests()).as("tested one by one").containsExactly(tests("one", 3), tests("one", 3));
        for (String one : List.of("1", "3")) {
            recorded("", FILE, "apply", code, one);
            assertThat(changes(history()).getLast().tests()).as(one).containsExactly(tests("one", 3));
        }
        assertThat(changes(history()).getLast().why()).hasSize(1);
    }

    @Test
    void knowRecordsTheQuestionsButOnlyThoseWithAnAnswer() {
        assertThat(recorded("", FILE, "know", base64("Support"), base64("How long does a refund take?"), base64("Two weeks"),
                base64("Support"), base64("Who pays?"), base64(""))).isZero();

        assertThat(changes(history()).getLast().why()).containsExactly("Support can answer: How long does a refund take?");
        assertThat(file()).contains("Two weeks");
    }

    @Test
    void theHistoryIsListedAndShowsWhatIsNotInItYet() {
        assertThat(recorded("", FILE, "history")).isZero();
        assertThat(printed).isEqualTo("There are no changes yet. The next run starts the history with the charters as they are now.\n");

        recorded("", FILE, "apply", code(List.of(change("Sales", "costs"))), "all");
        String history = history();
        String changed = file();
        assertThat(recorded(history, changed, "history")).isZero();
        assertThat(printed).contains("30 Dec 2026, 16:40", "Zoë", "50% → 100%", "first version").doesNotContain("by hand");

        assertThat(recorded(history, changed.replace("refunds\n", "refunds, vouchers\n"), "history")).isZero();
        assertThat(printed).endsWith("\nEdited by hand since then: Support. The next run makes that a change of its own.\n");

        assertThat(recorded(history, changed, "history", "2")).isZero();
        assertThat(printed).startsWith("Change 2, 30 Dec 2026, 16:40, Zoë, with the assistant\n").contains("- prices\n", "+ prices, costs\n");
        assertThat(recorded(history, changed, "history", "3")).isEqualTo(1);
        assertThat(printed).isEqualTo("There is no change 3. The newest is change 2.\n");
        assertThat(recorded(history, changed, "history", "two")).isEqualTo(2);
        assertThat(requests).isEmpty();
    }

    @Test
    void theEstimateSaysWhatWasEditedByHand() {
        assertThat(recorded("", FILE, "estimate")).isZero();
        assertThat(printed).as("there is no history yet").doesNotContain("by hand");

        recorded("", FILE, "apply", code(List.of(change("Sales", "costs"))), "all");
        assertThat(recorded(history(), FILE, "estimate")).isZero();
        assertThat(printed).contains("\nYou edited Sales by hand. It compares that with the charter from before, so the old text goes to your model provider, too.\n")
                .endsWith("\nEdited by hand since the last change: Sales. That becomes a change of its own in the history.\n");
        assertThat(requests).isEmpty();
    }

    // ------------------------------------------------------------------ edits by hand are tested (ADR-0037)

    private static final String WITH_COSTS = FILE.replace("answers: prices\n", "answers: prices, what things cost\n");

    @Test
    void suggestComparesWhatWasEditedByHandAndKeepsTheResult() {
        recorded("", WITH_COSTS, "edits");

        assertThat(recorded(printed, FILE, "suggest")).isZero();

        assertThat(printed).containsSubsequence("reached the right position", "Your edits by hand since change 1: Sales\n\n   WORSE: ",
                "     No longer reaches its position:\n       \"Is it expensive?\"\n", "No change to suggest");
        assertThat(printed.lines()).contains("Back: 1");
        List<CharterChange> changes = changes(marked());
        assertThat(changes).hasSize(2);
        assertThat(changes.getFirst().tests()).isEmpty();
        assertThat(changes.getLast().tests()).extracting(Tests::about).containsExactly("review", "edits by hand since change 1");
        assertThat(changes.getLast().tests().getLast()).satisfies(tests -> {
            assertThat(tests.model()).isEqualTo("small-model");
            assertThat(tests.verdict()).contains("worse");
            assertThat(tests.right().after()).isLessThan(tests.right().before().getAsDouble());
        });

        String history = marked();
        requests.clear();
        assertThat(recorded(history, FILE, "suggest")).isZero();
        assertThat(printed).as("once is enough").doesNotContain("Your edits by hand", "Back: ");
        assertThat(marked()).isEqualTo(history);
        assertThat(requests).noneMatch(request -> request.input().contains("what things cost"));
    }

    @Test
    void anEditThatIsNotWorseNeedsNoWayBack() {
        recorded("", FILE, "edits");

        assertThat(recorded(printed, WITH_COSTS, "suggest")).isZero();

        assertThat(printed).contains("Your edits by hand since change 1: Sales\n\n   CAN'T TELL: ").doesNotContain("Back: ");
        assertThat(changes(marked()).getLast().tests().getLast().verdict()).contains("can't tell");
    }

    @Test
    void anEditWhoseTestFailedIsTestedTheNextTime() {
        recorded("", WITH_COSTS, "edits");
        failFor = "edit_questions";

        assertThat(recorded(printed, FILE, "suggest")).isEqualTo(1);

        assertThat(printed).contains("HTTP 401");
        assertThat(changes(marked()).getLast().tests()).as("what the review measured is kept").extracting(Tests::about).containsExactly("review");
        failFor = "";
        assertThat(recorded(marked(), FILE, "suggest")).isZero();
        assertThat(changes(marked()).getLast().tests()).extracting(Tests::about).containsExactly("review", "edits by hand since change 1");
    }

    @Test
    void anEditWhoseTestIsIncompleteIsTestedTheNextTime() {
        recorded("", WITH_COSTS, "edits");
        unusable = "edit_questions";

        assertThat(recorded(printed, FILE, "suggest")).isZero();

        assertThat(printed).contains("   CAN'T TELL: ", "   Part of this test is missing, so the next run does it again.");
        assertThat(changes(marked()).getLast().tests()).extracting(Tests::about).containsExactly("review");
        unusable = "";
        assertThat(recorded(marked(), FILE, "suggest")).isZero();
        assertThat(changes(marked()).getLast().tests()).extracting(Tests::about).containsExactly("review", "edits by hand since change 1");
    }

    @Test
    void theWayBackIsThereEvenIfItStopsLater() {
        recorded("", WITH_COSTS, "edits");
        failFor = "charter_suggestions";

        assertThat(recorded(printed, FILE, "suggest")).isEqualTo(1);

        assertThat(printed.lines()).contains("Back: 1");
        assertThat(changes(marked()).getLast().tests()).extracting(Tests::about).as("so the next run doesn't say it").contains("edits by hand since change 1");
    }

    @Test
    void aCharterThatYouTookOutNeverGoesToTheModel() {
        String support = FILE.substring(FILE.indexOf("      answers: refunds"));
        recorded("", FILE, "edits");
        recorded(printed, FILE.replace(support, ""), "estimate");
        assertThat(printed).contains("1 position has no charter yet").doesNotContain("You edited");

        recorded("", FILE, "edits");
        assertThat(recorded(printed, FILE.replace(support, ""), "draft", base64("returns"))).isZero();
        assertThat(recorded(history(), file(), "suggest")).isZero();

        assertThat(requests).isNotEmpty().noneMatch(request -> request.input().contains("14 days"));
    }

    @Test
    void anEditThatNoQuestionCouldTestStaysUntested() {
        recorded("", WITH_COSTS, "edits");
        noQuestions = true;

        assertThat(recorded(printed, FILE, "suggest")).isZero();

        assertThat(printed).contains("   Not tested, because there was no question");
        assertThat(changes(marked()).getLast().tests()).isEmpty();
    }

    @Test
    void theResultBelongsToTheEditEvenIfFirstChartersCameAfterIt() {
        String support = FILE.substring(FILE.indexOf("      answers: refunds"));
        recorded("", WITH_COSTS.replace(support, ""), "edits");
        recorded(printed, FILE.replace(support, ""), "edits");
        assertThat(recorded(printed, FILE.replace(support, ""), "draft", base64("refunds"))).isZero();

        assertThat(recorded(history(), file(), "suggest")).isZero();

        List<CharterChange> changes = changes(marked());
        assertThat(changes).extracting(CharterChange::how).containsExactly(CharterChange.How.HAND, CharterChange.How.HAND, CharterChange.How.ASSISTANT);
        assertThat(changes.get(1).tests()).extracting(Tests::about).containsExactly("edits by hand since change 1");
        assertThat(changes.get(2).tests()).extracting(Tests::about).containsExactly("review");
    }

    @Test
    void withoutAHistoryOrWithAFirstVersionThereIsNothingToCompare() {
        assertThat(recorded("", FILE, "suggest")).isZero();
        assertThat(printed).doesNotContain("by hand");

        assertThat(run(FILE, Map.of("MODEL_API_KEY", "k"), "charters", "suggest")).isZero();
        assertThat(printed).doesNotContain("by hand");
        assertThat(requests).noneMatch(request -> request.output().name().equals("edit_questions"));
    }

    /** The history between the other lines that suggest prints. */
    private String marked() {
        return printed.lines().filter(line -> line.startsWith("History: ")).map(line -> line.substring(9) + "\n").collect(Collectors.joining());
    }

    @Test
    void editsPrintsTheHistoryWithWhatWasEditedByHand() {
        assertThat(recorded("", FILE, "edits")).isZero();
        String first = printed;
        assertThat(changes(first)).singleElement().satisfies(change -> assertThat(change.why()).containsExactly("first version"));

        assertThat(recorded(first, FILE, "edits")).isZero();
        assertThat(printed).as("nothing new").isEqualTo(first);
        assertThat(recorded(first, FILE.replace("answers: prices", "answers: costs"), "edits")).isZero();
        assertThat(printed).startsWith(first);
        assertThat(changes(printed).getLast().charters()).containsOnlyKeys("Sales");
        assertThat(recorded("", FILE, "edits", "3")).isEqualTo(2);
        assertThat(run(FILE, Map.of(), "charters", "edits")).as("without a history").isEqualTo(2);
        assertThat(requests).isEmpty();
    }

    @Test
    void erasePrintsTheHistoryWithoutTheCharterAndRestoreSaysSo() {
        recorded("", FILE.replace("answers: prices", "answers: prices, Zoës Nummer 0151"), "apply", code(List.of(change("Support", "costs"))), "all");
        String history = history();

        assertThat(recorded(history, FILE, "erase", base64("zoës  nummer"))).isZero();

        assertThat(printed).doesNotContain("0151", FILE).hasLineCount(2);
        assertThat(changes(printed).getFirst().charters().get("Sales")).contains(CharterChange.ERASED);
        assertThat(changes(printed).getLast()).isEqualTo(changes(history).getLast());
        String erased = printed;
        assertThat(recorded(erased, FILE, "restore", "1")).isEqualTo(1);
        assertThat(messages).isEqualTo("""
                What Sales said then was erased, so it keeps the charter it has.
                All other charters are already as they were after change 1.
                """);
        assertThat(recorded(history, FILE, "erase", "%")).isEqualTo(2);
        assertThat(recorded(history, FILE, "erase", base64(" "))).isEqualTo(2);
        assertThat(recorded("<<<\n", FILE, "erase", base64("0151"))).isEqualTo(1);
        assertThat(printed).as("or that would be the new history").isEmpty();
        assertThat(run(FILE, Map.of(), "charters", "erase", base64("0151"))).as("without a history").isEqualTo(2);
        assertThat(requests).isEmpty();
    }

    @Test
    void restorePrintsTheFileAndSaysWhatItWouldDo() {
        recorded("", FILE, "apply", code(List.of(change("Sales", "costs"))), "all");
        String history = history();
        String edited = file().replace("      leaves to others: launches (Zoë)\n", "") + """
                    - title: Lab
                      held by: zoe
                      answers: tests
                """;

        assertThat(recorded(history, edited, "restore", "1")).isZero();

        assertThat(changes(history())).extracting(CharterChange::how).containsExactly(CharterChange.How.HAND, CharterChange.How.ASSISTANT,
                CharterChange.How.HAND, CharterChange.How.RESTORE);
        assertThat(history()).startsWith(history);
        assertThat(file()).contains("answers: prices\n", "launches (Zoë)", "answers: tests\n");
        assertThat(messages).isEqualTo("""
                The file has edits that are in no change yet. They become change 3, so that you can bring them back, too.

                Change 4 brings back the charters as they were after change 1:

                     Sales, answers
                       - prices, costs
                       + prices
                     Sales, leaves to others
                       + launches (Zoë)

                Lab had no charter then, so it keeps the one it has.
                """);
        assertThat(requests).isEmpty();
    }

    @Test
    void factsWithoutAnswersCanBeBroughtBack() {
        String unfinished = FILE.replace("      answers: refunds\n      knows: Refunds take 14 days.\n", "      knows: Vouchers never expire.\n");
        recorded("", FILE, "apply", code(List.of(change("Sales", "costs"))), "all");
        String history = history();

        assertThat(recorded(history, unfinished, "restore", "1")).isZero();
        assertThat(file()).isEqualTo(FILE);
        assertThat(recorded(history(), FILE, "restore", "3")).isZero();

        assertThat(file()).contains("knows: Vouchers never expire.\n").doesNotContain("refunds");
        assertThat(changes(history())).hasSize(5);
        recorded(history, FILE.replace("      answers: refunds\n      knows: Refunds take 14 days.\n", ""), "restore", "1");
        assertThat(messages).contains("     Support, answers\n       + refunds\n").as("nobody has erased anything").doesNotContain("erased");
    }

    @Test
    void restoreBringsBackNoPositionsAndSaysWhenThereIsNothingToDo() {
        recorded("", FILE, "apply", code(List.of(change("Sales", "costs"))), "all");
        String history = history();
        String changed = file();
        String without = changed.substring(0, changed.indexOf("    - title: Support"));

        assertThat(recorded(history, without, "restore", "1")).isZero();
        assertThat(messages).contains("Support isn't in the file any more. Only charters are brought back, not positions.");
        assertThat(file()).doesNotContain("Support");

        assertThat(recorded(history, without, "restore", "2")).isEqualTo(1);
        assertThat(printed).isEmpty();
        assertThat(messages).isEqualTo("""
                Support isn't in the file any more. Only charters are brought back, not positions.
                All other charters are already as they were after change 2.
                """);

        assertThat(recorded(history, changed, "restore", "2")).isEqualTo(1);
        assertThat(printed).isEmpty();
        assertThat(messages).isEqualTo("The charters are already as they were after change 2.\n");
        assertThat(recorded(history, changed, "restore", "9")).isEqualTo(1);
        assertThat(messages).contains("There is no change 9.");
        assertThat(recorded(history, changed, "restore")).isEqualTo(2);
    }

    @Test
    void anUnreadableHistoryStopsBeforeItCostsAnything() {
        for (String[] command : List.of(new String[] {"estimate"}, new String[] {"suggest"}, new String[] {"history"})) {
            assertThat(recorded("<<<<<<< HEAD\n", FILE, command)).isEqualTo(1);
            assertThat(printed).startsWith("The history can't be read.\n  line 1: ").doesNotContain("Edited");
        }
        assertThat(recorded("{}\n", FILE, "restore", "1")).isEqualTo(1);
        assertThat(printed).as("no file").isEmpty();
        assertThat(messages).startsWith("The history can't be read.");
        assertThat(requests).isEmpty();
    }

    @Test
    void aHistoryThatIsNotUtf8IsLeftAlone() {
        recorded("", FILE, "apply", code(List.of(change("Sales", "costs"))), "all");
        byte[] latin = history().getBytes(StandardCharsets.ISO_8859_1);
        byte[] yaml = FILE.getBytes(StandardCharsets.UTF_8);
        byte[] both = Arrays.copyOf(latin, latin.length + yaml.length);
        System.arraycopy(yaml, 0, both, latin.length, yaml.length);

        assertThat(run(both, Map.of("MODEL_API_KEY", "k"), "charters", "--history", String.valueOf(latin.length), "2026-12-30T16:40:05+05:30", "", "estimate"))
                .isEqualTo(1);
        assertThat(printed).isEqualTo("The history isn't in UTF-8, so changing it could damage it. Save it as UTF-8 first.\n");
    }

    @Test
    void aReviewWithoutQuestionsHasNoNumbers() {
        Review none = new Review(0, List.of("Too broad?"), 0, 0, OptionalDouble.empty(), List.of(), List.of(), List.of(),
                new Usage(1, new TokenUsage(1, 1, 0)));

        assertThat(Measured.of(none, "small-model")).isEmpty();
    }

    @Test
    void whatIsNotAHistoryIsNotUnderstood() {
        for (List<String> bad : List.of(List.of("x", "2026-12-30T16:40:05+05:30", ""), List.of("-1", "2026-12-30T16:40:05+05:30", ""),
                List.of("0", "yesterday", ""), List.of("0", "2026-12-30T16:40:05+05:30", "&"))) {
            List<String> args = new ArrayList<>(List.of("charters", "--history"));
            args.addAll(bad);
            args.add("history");
            assertThat(run(FILE, Map.of(), args.toArray(String[]::new))).as(bad.toString()).isEqualTo(2);
        }
        assertThat(run(FILE, Map.of(), "charters", "history")).as("without one").isEqualTo(2);
        assertThat(run(FILE, Map.of(), "charters", "restore", "1")).isEqualTo(2);
    }

    @Test
    void aNameIsOneLineAndNeverEmpty() {
        for (Map.Entry<String, String> name : Map.of("", "unknown", "  ", "unknown", " Maya\n Berg\t", "Maya Berg").entrySet()) {
            run(FILE, Map.of(), "charters", "--history", "0", "2026-12-30T16:40:05+05:30", base64(name.getKey()), "apply",
                    code(List.of(change("Sales", "costs"))), "all");
            assertThat(changes(history()).getFirst().who()).isEqualTo(name.getValue());
        }
    }

    private static String base64(String line) {
        return java.util.Base64.getEncoder().encodeToString(line.getBytes(StandardCharsets.UTF_8));
    }

    private static String code(List<Suggestion> suggestions) {
        return Offer.code(new Offer(suggestions.stream().map(one -> new Offer.Offered(one, tests(one.topic(), 3))).toList(), Optional.empty()));
    }

    private static Tests tests(String about, int questions) {
        return new Tests(about, "small-model", questions, new Share(OptionalDouble.of(0.5), 1), new Share(OptionalDouble.of(0), 0.5), Optional.empty(),
                Optional.of("better"));
    }

    private static Suggestion change(String title, String add) {
        return new Suggestion(1, "t", title, List.of(new Edit(title, Edit.Part.ANSWERS, "", add)));
    }

    /** With the history of the file, as deploy/charters.sh does it. */
    private int recorded(String history, String yaml, String... args) {
        List<String> all = new ArrayList<>(List.of("charters", "--history", String.valueOf(history.getBytes(StandardCharsets.UTF_8).length),
                "2026-12-30T16:40:05+05:30", base64("Zoë")));
        all.addAll(List.of(args));
        return run(history + yaml, Map.of("MODEL_API_KEY", "k"), all.toArray(String[]::new));
    }

    /** What a command prints that changes the file: first the history, then an empty line, then the file. */
    private String history() {
        return printed.substring(0, printed.indexOf("\n\n") + 1);
    }

    private String file() {
        return printed.substring(printed.indexOf("\n\n") + 2);
    }

    private static List<CharterChange> changes(String history) {
        return new HistoryFile(history).history().changes();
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
            if (request.output().name().equals(failFor)) {
                throw new LlmException(LlmException.Kind.PERMANENT, "HTTP 401");
            }
            if (request.output().name().equals(unusable)) {
                throw new LlmException(LlmException.Kind.INVALID_OUTPUT, "no JSON");
            }
            return new LlmResult(switch (request.output().name()) {
                case "test_questions" -> Map.of("questions", noQuestions ? List.of() : List.of(
                        request.input().contains("title=\"Sales\"") ? "What does it cost?" : "How long does a refund take?"));
                case "routing_decision" -> request.input().contains("<question>Is it expensive?") && request.input().contains("what things cost")
                        ? to("Sales", request) : request.input().matches("(?s).*<question>(What does it cost|Is it expensive).*") ? Map.of("action", "decline", "targets", List.of(), "reason", "r", "notAsked", List.of())
                        : request.input().contains("prices, refunds") ? both(request) : to("Support", request);
                case "has_answer" -> Map.of("hasAnswer", false);
                case "contradictions" -> Map.of("contradictions", List.of());
                case "charter_parts" -> Map.of("topics", List.of(com.orgask.llm.PromptText.unescape(
                        request.input().replaceAll("(?s).*<said>(.*)</said>.*", "$1"))), "leavesToOthers", List.of(), "facts", List.of());
                case "charter_suggestions" -> Map.of("suggestions", suggestions);
                case "shared_topics" -> Map.of("topics", topics);
                case "edit_questions" -> Map.of("questions", !noQuestions && request.input().replaceAll("(?s)<other_version>.*", "").contains("what things cost")
                        ? List.of("Is it expensive?") : List.of());
                case "needs_several" -> Map.of("needsSeveral", false);
                case "about_topic" -> Map.of("isAboutTopic", true);
                case "topic_questions" -> Map.of("questions", List.of(request.input().contains("<topic>refunds") ? "Can I get my money back?" : "Is it expensive?"));
                default -> throw new AssertionError(request.output().name());
            }, request.model(), new TokenUsage(100, 10, 0));
        };
    }

    private static Map<String, Object> both(LlmRequest request) {
        return Map.of("action", "delegate", "reason", "r", "notAsked", List.of(), "targets", java.util.stream.Stream.of("Sales", "Support")
                .flatMap(title -> ((List<?>) to(title, request).get("targets")).stream()).toList());
    }

    private static Map<String, Object> to(String title, LlmRequest request) {
        return Map.of("action", "delegate", "reason", "r", "notAsked", List.of(), "targets", List.of(Map.of("nodeId",
                request.input().replaceAll("(?s).*<report id=\"([^\"]+)\" title=\"" + title + "\".*", "$1"), "question", "How long?")));
    }
}
