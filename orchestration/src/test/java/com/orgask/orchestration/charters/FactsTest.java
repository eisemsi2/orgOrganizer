package com.orgask.orchestration.charters;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.orgask.core.Charter;
import com.orgask.graph.BindingKind;
import com.orgask.llm.LlmClient;
import com.orgask.llm.LlmException;
import com.orgask.llm.LlmRequest;
import com.orgask.llm.LlmResult;
import com.orgask.llm.TokenUsage;
import com.orgask.orchestration.charters.Facts.Told;
import java.time.Duration;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/** ADR-0031: what a person answers goes into the agent's charter as they said it, with its question. */
class FactsTest {

    private static final LocalDate TODAY = LocalDate.of(2026, 12, 31);
    private static final String PRINTER = "What if the printer is broken?";
    private static final String WIFI = "What's the wifi called?";

    private final List<LlmRequest> requests = Collections.synchronizedList(new ArrayList<>());
    /** Whether the charter has the answer, by question; yes if it isn't here. The last one repeats. */
    private final Map<String, List<Boolean>> hasAnswer = new HashMap<>();
    private LlmException failure;
    private boolean unusable;

    @Test
    void theAnswerIsWrittenDownWithItsQuestionAndTheDate() {
        Facts.Added added = add(new Told("IT", PRINTER, "  Turn it off\tand on, then call \"Kim\" <4711> "));

        assertThat(added.charters()).containsExactly(Map.entry("IT", new Charter("printers, wifi", Optional.of("phones (Office)"), Optional.of("""
                As of 1 May 2026:
                Passwords change every 90 days
                As of 31 December 2026:
                What if the printer is broken? Turn it off and on, then call "Kim" <4711>"""))));
        assertThat(added.changes()).extracting(Suggestions.Change::before).containsExactly(it().charter());
    }

    @Test
    void severalAnswersOnOneDayShareTheDate() {
        Position bot = agent("Bot", new Charter("news", Optional.empty(), Optional.empty()));
        List<Told> told = List.of(new Told("Bot", "Who writes?", "Kim"), new Told("IT", WIFI, "guest"), new Told("Bot", "When?", "Mondays"));

        Facts.Added added = facts(org(it(), bot)).add(told, TODAY, step -> { });
        assertThat(added.charters().get("Bot").knows()).contains("As of 31 December 2026:\nWho writes? Kim\nWhen? Mondays");
        assertThat(added.charters().get("IT").knows().orElseThrow()).endsWith("\nAs of 31 December 2026:\nWhat's the wifi called? guest");

        Position later = agent("Bot", added.charters().get("Bot"));
        assertThat(facts(org(later)).add(List.of(new Told("Bot", "Where?", "Here")), TODAY, step -> { }).charters().get("Bot").knows())
                .as("the same day again").contains("As of 31 December 2026:\nWho writes? Kim\nWhen? Mondays\nWhere? Here");
        assertThat(facts(org(later)).add(List.of(new Told("Bot", "Where?", "Here")), TODAY.plusDays(1), step -> { }).charters().get("Bot").knows())
                .as("the next day").contains("As of 31 December 2026:\nWho writes? Kim\nWhen? Mondays\nAs of 1 January 2027:\nWhere? Here");
    }

    @Test
    void whatNobodyAnsweredIsLeftOut() {
        Facts.Added added = add(new Told("IT", PRINTER, " \t"), new Told("IT", WIFI, "guest"));

        assertThat(added.charters().get("IT").knows().orElseThrow()).contains("guest").doesNotContain("printer");
        assertThat(added.checked()).isEqualTo(1);

        requests.clear();
        Facts.Added nothing = add(new Told("IT", PRINTER, ""));
        assertThat(nothing.changes()).isEmpty();
        assertThat(requests).isEmpty();
    }

    @Test
    void theNewCharterIsAskedTheSameQuestionsTwice() {
        Facts.Added added = add(new Told("IT", PRINTER, "Call Kim"), new Told("IT", WIFI, "guest"));

        assertThat(requests).hasSize(4).allMatch(request -> request.output().name().equals("has_answer")
                && request.input().contains("Call Kim") && request.input().contains("guest") && request.model().equals("small-model"));
        assertThat(added.checked()).isEqualTo(2);
        assertThat(added.without()).isEmpty();
        assertThat(added.used().calls()).isEqualTo(4);
    }

    @Test
    void anAnswerThatDoesNotAlwaysHelpIsNamedAndKept() {
        hasAnswer.put(PRINTER, List.of(true, false));
        hasAnswer.put(WIFI, List.of(false));

        Facts.Added added = add(new Told("IT", PRINTER, "Ask Kim"), new Told("IT", "Who is Kim?", "The boss"), new Told("IT", WIFI, "no idea"));

        assertThat(added.without()).extracting(Told::question).containsExactly(PRINTER, WIFI);
        assertThat(added.checked()).isEqualTo(3);
        assertThat(added.charters().get("IT").knows().orElseThrow()).contains("Ask Kim", "no idea");
    }

    @Test
    void whatCouldNotBeCheckedIsNotCalledAnswered() {
        unusable = true;

        Facts.Added added = add(new Told("IT", PRINTER, "Call Kim"));

        assertThat(added.checked()).isZero();
        assertThat(added.without()).isEmpty();
        assertThat(added.notChecked()).singleElement().asString().contains(PRINTER);
        assertThat(added.changes()).hasSize(1);
    }

    @Test
    void aPositionThatIsGoneStopsIt() {
        assertThatThrownBy(() -> add(new Told("Lab", PRINTER, "Call Kim"))).isInstanceOf(ReviewStopped.class)
                .hasMessageContaining("Lab").hasMessageContaining("changed");
        assertThat(requests).isEmpty();
    }

    @Test
    void aTitleIsFoundTheWayItWasPrinted() {
        Position odd = agent("IT  \n desk", new Charter("wifi", Optional.empty(), Optional.empty()));

        assertThat(facts(org(odd)).add(List.of(new Told("IT desk", WIFI, "guest")), TODAY, step -> { }).charters()).containsOnlyKeys("IT  \n desk");
    }

    @Test
    void aProviderThatCannotBeUsedStopsIt() {
        failure = new LlmException(LlmException.Kind.PERMANENT, "HTTP 401");

        assertThatThrownBy(() -> add(new Told("IT", PRINTER, "Call Kim"))).isInstanceOf(ReviewStopped.class).hasMessageContaining("HTTP 401");
    }

    @Test
    void theQuestionsToAskAreThoseThatNoAgentCouldAnswer() {
        Review review = new Review(3, List.of(), 1, 1, java.util.OptionalDouble.of(0), List.of(), List.of(new Finding.TooThin("Office"),
                new Finding.AgentCannotAnswer("IT", List.of(PRINTER, WIFI)), new Finding.AgentCannotAnswer("Bot", List.of("When?"))),
                List.of(), new Usage(1, new TokenUsage(1, 1, 0)));

        assertThat(Facts.missing(review)).containsExactly(new Told("IT", PRINTER, ""), new Told("IT", WIFI, ""), new Told("Bot", "When?", ""));
    }

    @Test
    void inWords() {
        hasAnswer.put(WIFI, List.of(false));
        assertThat(FactsText.of(add(new Told("IT", PRINTER, "Call Kim"), new Told("IT", WIFI, "no idea")), "muse-ember-1.1")).isEqualTo("""
                From your words:

                     IT, knows
                       - As of 1 May 2026: / Passwords change every 90 days
                       + As of 1 May 2026: / Passwords change every 90 days / As of 31 December 2026: / What if the printer is broken? Call Kim / What's the wifi called? no idea

                Asked again: 1 of 2 questions can be answered from the charter now. Still not:
                     IT: "What's the wifi called?"

                Used 3 calls to muse-ember-1.1: 300 tokens in and 100 out, less than 0.1 cents.""");

        hasAnswer.clear();
        assertThat(FactsText.of(add(new Told("IT", PRINTER, "Call Kim"), new Told("IT", WIFI, "guest")), "m"))
                .contains("Asked again: 2 of 2 questions can be answered from the charter now.\n").doesNotContain("Still not");
        unusable = true;
        assertThat(FactsText.of(add(new Told("IT", PRINTER, "Call Kim")), "m")).contains("Not checked:\n     Whether").doesNotContain("Asked again");
    }

    // ------------------------------------------------------------------ helpers

    private Facts.Added add(Told... told) {
        return facts(org(it())).add(Arrays.asList(told), TODAY, step -> { });
    }

    private Facts facts(Position top) {
        LlmClient client = request -> {
            requests.add(request);
            if (failure != null) {
                throw failure;
            }
            if (unusable) {
                throw new LlmException(LlmException.Kind.INVALID_OUTPUT, "no JSON");
            }
            Map.Entry<String, List<Boolean>> known = hasAnswer.entrySet().stream()
                    .filter(entry -> request.input().contains("<question>" + com.orgask.llm.PromptText.escape(entry.getKey()))).findFirst()
                    .orElse(Map.entry("", List.of(true)));
            synchronized (hasAnswer) {
                boolean yes = known.getValue().getFirst();
                if (known.getValue().size() > 1) {
                    hasAnswer.put(known.getKey(), known.getValue().subList(1, known.getValue().size()));
                }
                return new LlmResult(Map.of("hasAnswer", yes), request.model(), new TokenUsage(100, 20, 0));
            }
        };
        return new Facts(client, "small-model", top, Duration.ZERO);
    }

    private static Position org(Position... reports) {
        return new Position("CEO", new Charter("strategy", Optional.empty(), Optional.empty()), BindingKind.HUMAN, true, List.of(reports));
    }

    private static Position it() {
        return agent("IT", new Charter("printers, wifi", Optional.of("phones (Office)"),
                Optional.of("As of 1 May 2026:\nPasswords change every 90 days")));
    }

    private static Position agent(String title, Charter charter) {
        return new Position(title, charter, BindingKind.AGENT, false, List.of());
    }
}
