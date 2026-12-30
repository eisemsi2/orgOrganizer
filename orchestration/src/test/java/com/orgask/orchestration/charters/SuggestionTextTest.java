package com.orgask.orchestration.charters;

import static org.assertj.core.api.Assertions.assertThat;

import com.orgask.core.Charter;
import com.orgask.llm.TokenUsage;
import com.orgask.orchestration.charters.Edit.Part;
import com.orgask.orchestration.charters.Score.Pair;
import com.orgask.orchestration.charters.Suggestions.Change;
import com.orgask.orchestration.charters.Suggestions.Together;
import com.orgask.orchestration.charters.Suggestions.Tried;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class SuggestionTextTest {

    private static final Usage USED = new Usage(343, new TokenUsage(191_234, 112_000, 9_000));
    private static final Suggestion REFUNDS = new Suggestion(1, "refunds", "Billing", List.of(
            new Edit("Support", Part.ANSWERS, "refunds, ", ""), new Edit("Support", Part.LEAVES_TO_OTHERS, "", "refunds (Billing)")));
    private static final Suggestion OUTAGES = new Suggestion(4, "outages", "App", List.of(new Edit("Head", Part.ANSWERS, "", "outages (App)")));
    private static final Suggestion MACHINES = new Suggestion(2, "broken machines", "Support", List.of(
            new Edit("Billing", Part.ANSWERS, "payment problems", "")));

    private static final Tried GOOD = new Tried(REFUNDS, List.of(new Change("Support", charter("returns, refunds, broken machines", null),
            charter("returns, broken machines", "refunds (Billing)"))),
            new Comparison(Verdict.BETTER, List.of(score("Q1", true, 0.5, 1), score("Q2", true, 0, 1), score("Q3", false, 1, 0.5)),
                    List.of(), List.of(), List.of("Q3")), List.of("Can I see all refunds?"));
    private static final Tried UNCLEAR = new Tried(OUTAGES, List.of(new Change("Head", charter("the roadmap", null),
            charter("the roadmap, outages (App)", null))),
            new Comparison(Verdict.CANNOT_TELL, List.of(score("Q4", true, 0.5, 1)), List.of(), List.of(), List.of()), List.of());
    private static final Tried USELESS = new Tried(OUTAGES, UNCLEAR.changes(),
            new Comparison(Verdict.CANNOT_TELL, List.of(score("Q4", true, 0, 0)), List.of(), List.of(), List.of()), List.of());
    private static final Tried BAD = new Tried(MACHINES, List.of(new Change("Billing", charter("invoices, payment problems", null),
            charter("invoices", null))), new Comparison(Verdict.WORSE, List.of(score("Q5", true, 0, 1), score("Lost?", false, 1, 0)),
            List.of("Lost?"), List.of("Gone?"), List.of()), List.of());

    @Test
    void aSettledTopicWithoutAChangeIsNamed() {
        assertThat(SuggestionText.of(new Suggestions(List.of(), Optional.empty(), List.of(), List.of(),
                List.of(new Suggestions.Settled("returns", "Billing"), new Suggestions.Settled("opening hours", "Support")), List.of(), USED), "m"))
                .startsWith("""
                        No change to suggest.

                        It found no change for these topics. Run this again, or write it into the charters yourself:
                           Returns: Billing answers.
                           Opening hours: Support answers.
                        """);
    }

    @Test
    void whatChangesHowItDidAndWhatItCost() {
        Suggestions suggestions = new Suggestions(List.of(UNCLEAR, BAD, GOOD), Optional.of(new Together(List.of(REFUNDS, OUTAGES),
                new Comparison(Verdict.BETTER, List.of(score("Q1", true, 0.5, 1), score("Q3", false, 1, 0.5)), List.of(), List.of(),
                        List.of()))), List.of(), List.of(3), List.of(), List.of("Some questions for the tests: cut off"), USED);

        assertThat(SuggestionText.of(suggestions, "muse-ember-1.1")).isEqualTo("""
                2 changes you can make. Each was tested on new questions.

                1. Refunds: Billing answers. For finding 1.
                     Support, answers
                       - returns, refunds, broken machines
                       + returns, broken machines
                     Support, leaves to others
                       + refunds (Billing)
                   BETTER: 2 new questions about it went only to Billing 25% of the time, now 100%.
                     Got worse, which can be chance:
                       "Q3"
                     Now goes to Billing, as this change says:
                       "Can I see all refunds?"

                2. Outages: App answers. For finding 4.
                     Head, answers
                       - the roadmap
                       + the roadmap, outages (App)
                   CAN'T TELL: 1 new question about it went only to App 50% of the time, now 100%.

                Both together: BETTER. 2 test questions, before and now:
                   75% → 75%  reached the right position
                   75% → 75%  reached nobody else

                Tried, but it makes something worse:

                   Broken machines: Support answers. For finding 2.
                     Billing, answers
                       - invoices, payment problems
                       + invoices
                     No longer reaches its position:
                       "Lost?"
                     The agent's charter no longer has the answer:
                       "Gone?"

                For finding 3 it has no suggestion.

                Not checked:
                     Some questions for the tests: cut off

                Used 343 calls to muse-ember-1.1: 191,000 tokens in and 112,000 out, about 5.3 cents, with the review.""");
    }

    @Test
    void theOnesToPickFromComeInTheOrderOfTheirNumbers() {
        assertThat(SuggestionText.offered(new Suggestions(List.of(UNCLEAR, BAD, GOOD), Optional.empty(), List.of(), List.of(), List.of(), List.of(), USED)))
                .containsExactly(REFUNDS, OUTAGES);
    }

    @Test
    void aLongTextIsShownAroundTheChange() {
        String before = "Plans the week with everybody who works on the product. ".repeat(4) + "Answers for refunds. "
                + "Writes the report for the board every month. ".repeat(4).strip();
        Tried tried = new Tried(REFUNDS, List.of(new Change("Support", charter(before, null),
                charter(before.replace("Answers for refunds. ", ""), null))), GOOD.comparison(), List.of());

        String text = SuggestionText.of(new Suggestions(List.of(tried), Optional.empty(), List.of(), List.of(), List.of(), List.of(), USED), "m");

        assertThat(text).contains("- … ").contains("Answers for refunds.").contains(" …\n");
        assertThat(text.lines()).allMatch(line -> line.length() < 180);
    }

    @Test
    void severalLinesBecomeOne() {
        Tried tried = new Tried(REFUNDS, List.of(new Change("Support", charter("returns\nrefunds", null), charter("returns", null))),
                GOOD.comparison(), List.of());

        assertThat(SuggestionText.of(new Suggestions(List.of(tried), Optional.empty(), List.of(), List.of(), List.of(), List.of(), USED), "m"))
                .contains("       - returns / refunds\n       + returns\n");
    }

    @Test
    void whenNothingCanBeSuggested() {
        assertThat(SuggestionText.of(new Suggestions(List.of(), Optional.empty(), List.of(), List.of(), List.of(), List.of(), USED), "m"))
                .startsWith("No change to suggest: what is left to look at needs somebody who knows the company.\n");
        assertThat(SuggestionText.of(new Suggestions(List.of(BAD), Optional.empty(), List.of(), List.of(), List.of(), List.of(), USED), "m"))
                .startsWith("No change to suggest.\n\nTried, but it makes something worse:\n");
    }

    @Test
    void whatImprovedNothingIsNamedButNotOffered() {
        Suggestions suggestions = new Suggestions(List.of(USELESS, GOOD), Optional.empty(), List.of(), List.of(), List.of(), List.of(), USED);

        assertThat(SuggestionText.offered(suggestions)).containsExactly(REFUNDS);
        assertThat(SuggestionText.of(suggestions, "m")).startsWith("1 change you can make.").contains("""

                Tried, but it improved nothing:

                   Outages: App answers. For finding 4.
                     Head, answers
                       - the roadmap
                       + the roadmap, outages (App)
                     1 new question about it went only to App 0% of the time, now 0%.
                """);
    }

    @Test
    void worseWithoutALostQuestionSaysWhy() {
        Tried tried = new Tried(MACHINES, BAD.changes(), new Comparison(Verdict.WORSE, List.of(score("A", false, 1, 0.5), score("B", false, 1, 0.5)),
                List.of(), List.of(), List.of("A", "B")), List.of());

        assertThat(SuggestionText.of(new Suggestions(List.of(tried), Optional.empty(), List.of(), List.of(), List.of(), List.of(), USED), "m"))
                .contains("     Got worse:\n       \"A\"\n       \"B\"\n");
    }

    @Test
    void whatCannotBeCombinedSaysSo() {
        Suggestions suggestions = new Suggestions(List.of(GOOD, UNCLEAR, UNCLEAR), Optional.of(new Together(List.of(REFUNDS, REFUNDS), GOOD.comparison())),
                List.of(OUTAGES), List.of(2, 5), List.of(), List.of(), USED);

        assertThat(SuggestionText.of(suggestions, "m")).contains("2 of them together: BETTER.")
                .contains("     Can't be combined with those above: it changes the same words.\n").contains("For findings 2 and 5 it has no suggestion.\n");
    }

    @Test
    void ofTwoThatCannotBeCombinedTheSecondSaysSo() {
        Suggestions suggestions = new Suggestions(List.of(GOOD, UNCLEAR), Optional.empty(), List.of(OUTAGES), List.of(), List.of(), List.of(), USED);

        assertThat(SuggestionText.of(suggestions, "m")).startsWith("2 changes you can make.").containsOnlyOnce("Can't be combined");
    }

    @Test
    void whatWasNotTestedIsNotOffered() {
        Tried untested = new Tried(OUTAGES, UNCLEAR.changes(), new Comparison(Verdict.CANNOT_TELL, List.of(score("Q", false, 1, 1)), List.of(),
                List.of(), List.of()), List.of());
        Suggestions suggestions = new Suggestions(List.of(untested), Optional.empty(), List.of(), List.of(), List.of(), List.of("Stopped at the limit"), USED);

        assertThat(SuggestionText.offered(suggestions)).isEmpty();
        assertThat(SuggestionText.of(suggestions, "m")).startsWith("""
                No change to suggest.

                Not tested, so not offered:

                   Outages: App answers. For finding 4.
                     Head, answers
                       - the roadmap
                       + the roadmap, outages (App)

                Not checked:
                """);
    }

    @Test
    void ifTogetherTheyAreWorseItSaysSoAndNamesTheQuestion() {
        Suggestions suggestions = new Suggestions(List.of(GOOD, UNCLEAR, GOOD), Optional.of(new Together(List.of(REFUNDS, OUTAGES, REFUNDS),
                BAD.comparison())), List.of(), List.of(), List.of(), List.of(), USED);

        assertThat(SuggestionText.of(suggestions, "m")).contains("All 3 together: WORSE.").contains("\"Lost?\"")
                .contains("   Take fewer of them, and review the file again.\n");
    }

    private static Score score(String question, boolean topic, double before, double after) {
        return new Score(question, "Billing", topic, new Pair(before, after), new Pair(before, after), Optional.empty());
    }

    private static Charter charter(String answers, String leaves) {
        return new Charter(answers, Optional.ofNullable(leaves), Optional.empty());
    }
}
