package com.orgask.orchestration.charters;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.orgask.core.Charter;
import com.orgask.graph.BindingKind;
import com.orgask.llm.LlmException;
import com.orgask.llm.LlmRequest;
import com.orgask.orchestration.FakeLlmClient;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

/** FR-B11 with a scripted router: where one question goes, and how that reads. */
class RoutePreviewTest {

    private static final String QUESTION = "How long does a refund take, and who approves it?";
    private static final Pattern REPORT = Pattern.compile("<report id=\"([^\"]+)\" title=\"([^\"]+)\">");
    private static final Pattern NODE = Pattern.compile("<node id=\"[^\"]*\" title=\"([^\"]+)\"");

    /** What each position does with the question, one after the other; the last one stays. */
    private final Map<String, List<Choice>> choices = new HashMap<>();
    private final Map<String, Integer> asked = new ConcurrentHashMap<>();
    private final FakeLlmClient model = new FakeLlmClient(this::route);

    private final Position billing = position("Billing", BindingKind.AGENT, true);
    private final Position support = position("Support", BindingKind.HUMAN, true);
    private final Position rental = position("Rental", BindingKind.HUMAN, false);
    private final Position customers = position("Head of Customers", BindingKind.HYBRID, true, billing, support, rental);
    private final Position it = position("IT", BindingKind.HUMAN, true);
    private final Position ceo = position("CEO", BindingKind.HUMAN, true, customers, it);

    private record Choice(String action, List<String> reports, List<String> notAsked) {}

    RoutePreviewTest() {
        choices.put("CEO", List.of(to("Head of Customers")));
        choices.put("Head of Customers", List.of(to("Billing")));
    }

    @Test
    void aClearQuestionAlwaysGoesToTheSamePosition() {
        Preview preview = preview();

        assertThat(preview.runs()).isEqualTo(5);
        assertThat(preview.outcomes()).containsExactly(new Preview.Outcome(List.of("Billing"), 5));
        assertThat(preview.stops()).extracting(stop -> stop.title()).containsExactly("CEO", "Head of Customers", "Billing");
        assertThat(preview.used().calls()).as("two choices, five times").isEqualTo(10);
        assertThat(PreviewText.of(preview, "muse-ember-1.1")).isEqualTo("""
                "How long does a refund take, and who approves it?"

                CEO                    5 of 5
                  Head of Customers    5 of 5
                    Billing            5 of 5   an agent answers

                Always the same: Billing.

                Why, in the router's words:
                     CEO: because of CEO
                     Head of Customers: because of Head of Customers

                Used 10 calls to muse-ember-1.1: 1,000 tokens in and 200 out, less than 0.1 cents.""");
    }

    @Test
    void whatChangesFromRunToRunIsCounted() {
        choices.put("CEO", List.of(to("Head of Customers", "IT"), to("Head of Customers"), to("IT"), new Choice("decline", List.of(), List.of()),
                to("Head of Customers")));
        choices.put("Head of Customers", List.of(to("Support")));

        Preview preview = preview();

        assertThat(preview.outcomes()).as("the most frequent one first, then in the order of the org").containsExactly(new Preview.Outcome(List.of("Support"), 2),
                new Preview.Outcome(List.of("Support", "IT"), 1), new Preview.Outcome(List.of("IT"), 1), new Preview.Outcome(List.of(), 1));
        assertThat(PreviewText.of(preview, "x")).contains("""
                CEO                    5 of 5   turns it down (1 time)
                  Head of Customers    3 of 5
                    Support            3 of 5   the holder is asked
                  IT                   2 of 5   the holder is asked

                Not always the same:
                     2 of 5  Support
                     1 of 5  Support and IT
                     1 of 5  IT
                     1 of 5  nobody

                Why it went to Support, in the router's words:
                     CEO: because of CEO
                """);
    }

    @Test
    void theReasonsAreFromARunThatWentTheUsualWay() {
        Choice usual = to("Head of Customers");
        for (int i = 0; i < 20; i++) {   // which of the five runs gets which answer is partly chance
            asked.clear();
            choices.put("CEO", i % 2 == 0 ? List.of(to("IT"), to("IT"), usual) : List.of(usual, usual, usual, to("IT")));

            assertThat(preview().stops()).filteredOn(stop -> stop.reason().isPresent()).extracting(Preview.Stop::title)
                    .containsExactly("CEO", "Head of Customers");
        }
    }

    @Test
    void aManagerCanAnswerInsteadOfPassingItOn() {
        choices.put("Head of Customers", List.of(new Choice("ask_holder", List.of(), List.of()), to("Billing")));

        assertThat(PreviewText.of(preview(), "x")).contains("  Head of Customers    5 of 5   an agent drafts, and the holder checks it (1 time)\n");

        choices.put("Head of Customers", List.of(new Choice("ask_holder", List.of(), List.of())));
        assertThat(PreviewText.of(preview(), "x")).contains("  Head of Customers    5 of 5   an agent drafts, and the holder checks it\n");
    }

    @Test
    void partsThatWereNotPassedOnAreShownWithThePositionThatDropsThem() {
        choices.put("CEO", List.of(new Choice("delegate", List.of("Head of Customers"), List.of("who approves it")), to("Head of Customers")));

        Preview preview = preview();

        // Another branch may still get it, so it doesn't say "nobody"
        assertThat(PreviewText.of(preview, "x")).contains("\nLeft out on the way:\n     CEO doesn't pass on \"who approves it\" (1 of 5)\n");
    }

    @Test
    void aPartThatTheRouterDidNotQuoteStillCounts() {
        choices.put("CEO", List.of(new Choice("delegate", List.of("Head of Customers"), List.of("the approval process"))));

        assertThat(PreviewText.of(preview(), "x")).contains("\nLeft out on the way:\n     CEO doesn't pass on a part that the router didn't quote (5 of 5)\n");
    }

    @Test
    void reportsThatTheLimitLeavesOutAreMentioned() {
        choices.put("Head of Customers", List.of(to("Billing", "Support")));

        Preview preview = new RoutePreview(model, "m", ceo, 4, 2, Duration.ZERO).run(QUESTION, progress -> {});

        assertThat(PreviewText.of(preview, "x")).as("in the words of a real answer, ADR-0024").contains("\nLeft out on the way:\n"
                + "     Head of Customers has more reports than the 2 that one question may go to, so some were not asked (5 of 5)\n");
        asked.clear();
        assertThat(PreviewText.of(new RoutePreview(model, "m", ceo, 4, 3, Duration.ZERO).run(QUESTION, progress -> {}), "x")).doesNotContain("Left out");
    }

    @Test
    void oneAloneCannotBeAsked() {
        assertThatThrownBy(() -> new RoutePreview(model, "m", it, 4, 8, Duration.ZERO).run(QUESTION, progress -> {}))
                .isInstanceOf(ReviewStopped.class).hasMessage("There is only one position, so a question can't go anywhere else.");
    }

    @Test
    void aQuestionThatEndsNowhereIsSaidPlainly() {
        choices.put("CEO", List.of(new Choice("decline", List.of(), List.of())));
        assertThat(PreviewText.of(preview(), "x")).contains("CEO    5 of 5   turns it down\n\nNobody would be asked, so the question stays without an answer.\n");

        choices.put("CEO", List.of(to("Head of Customers")));
        choices.put("Head of Customers", List.of(to("Rental")));
        assertThat(PreviewText.of(preview(), "x")).contains("Rental             5 of 5   nobody holds it, so nobody answers\n",
                "Nobody would be asked, so the question stays without an answer.");

        choices.put("Head of Customers", List.of(to("Rental", "Support")));
        assertThat(PreviewText.of(preview(), "x")).contains("nobody holds it, so nobody answers\n", "Always the same: Support.");
    }

    @Test
    void theRouterSeesTheQuestionAsItWasTyped() {
        new RoutePreview(model, "muse-ember-1.1", ceo, 4, 8, Duration.ZERO).run("  Is <b>this</b>\n safe? ", progress -> {});

        assertThat(model.requests().getFirst().input()).contains("Is &lt;b&gt;this&lt;/b&gt;\n safe?");
        assertThatThrownBy(() -> new RoutePreview(model, "m", ceo, 4, 8, Duration.ZERO).run(" \n", progress -> {}))
                .isInstanceOf(ReviewStopped.class).hasMessage("There is no question.");
        assertThatThrownBy(() -> new RoutePreview(model, "m", ceo, 4, 8, Duration.ZERO).run("x".repeat(4001), progress -> {}))
                .isInstanceOf(ReviewStopped.class).hasMessage("A question can have 4,000 characters at most.");
    }

    @Test
    void anAnswerThatCannotBeReadIsHandledLikeForARealQuestion() {
        model.answer(request -> {
            throw new LlmException(LlmException.Kind.INVALID_OUTPUT, "no JSON");
        });

        assertThat(PreviewText.of(preview(), "x")).contains("Always the same: Billing, Support and IT.")
                .contains("CEO: LLM router unavailable (invalid_output); rule-based routing: asks all 2 direct reports");
    }

    @Test
    void aProviderThatCannotBeUsedStopsIt() {
        model.answer(request -> {
            throw new LlmException(LlmException.Kind.PERMANENT, "HTTP 401");
        });

        assertThatThrownBy(this::preview).isInstanceOf(ReviewStopped.class).hasMessageContaining("HTTP 401");
    }

    private Preview preview() {
        return new RoutePreview(model, "muse-ember-1.1", ceo, 4, 8, Duration.ZERO).run(QUESTION, progress -> {});
    }

    private static Choice to(String... reports) {
        return new Choice("delegate", List.of(reports), List.of());
    }

    private Map<String, Object> route(LlmRequest request) {
        assertThat(request.output().name()).isEqualTo("routing_decision");
        Matcher node = NODE.matcher(request.input());
        assertThat(node.find()).isTrue();
        String title = node.group(1);
        List<Choice> planned = choices.getOrDefault(title, List.of(to()));
        Choice choice = planned.get(Math.min(asked.merge(title, 1, Integer::sum), planned.size()) - 1);
        List<Map<String, Object>> targets = new ArrayList<>();
        REPORT.matcher(request.input()).results().filter(report -> choice.reports().contains(report.group(2)))
                .forEach(report -> targets.add(Map.of("nodeId", report.group(1), "question", choice.notAsked().isEmpty() ? QUESTION : "How long does a refund take?")));
        return Map.of("action", choice.action(), "targets", targets, "reason", "because of " + title, "notAsked", choice.notAsked());
    }

    private static Position position(String title, BindingKind answeredBy, boolean held, Position... reports) {
        return new Position(title, new Charter("things", Optional.empty(), Optional.empty()), answeredBy, held, List.of(reports));
    }
}
