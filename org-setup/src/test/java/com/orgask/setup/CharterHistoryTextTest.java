package com.orgask.setup;

import static org.assertj.core.api.Assertions.assertThat;

import com.orgask.core.Charter;
import com.orgask.setup.CharterChange.Share;
import com.orgask.setup.CharterChange.Tests;
import com.orgask.setup.CharterHistory.Run;
import java.time.OffsetDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalDouble;
import org.junit.jupiter.api.Test;

/** ADR-0034: what a person reads. */
class CharterHistoryTextTest {

    private static final OffsetDateTime AT = OffsetDateTime.parse("2026-12-28T09:05:00+05:30");
    private final Charter prices = new Charter("prices", Optional.empty(), Optional.empty());
    private final CharterHistory history = history();

    @Test
    void theNewestChangeComesFirst() {
        assertThat(CharterHistoryText.of(history)).isEqualTo("""
                    when                 who    changed      right position   nobody else
                4   2 Jan 2027, 09:05    Tom    1 charter                                            back to change 1
                3   30 Dec 2026, 09:05   Maya   2 charters   50% → 100%       45% → 90%     better   refunds: Billing answers
                2   29 Dec 2026, 09:05   Tom    1 charter                                            edited by hand
                1   28 Dec 2026, 09:05   Maya   2 charters   92%              71%                    first version

                Every change was tested with its own questions, so compare the numbers in one line, not from line to line.""");
        assertThat(CharterHistoryText.of(CharterHistory.EMPTY)).isEqualTo("There are no changes yet.");
    }

    @Test
    void whatWasErasedIsSaidAndNotGuessed() {
        CharterHistory erased = history.withEdits(Map.of("Sales", prices), new Run(AT.plusDays(6), "Tom")).without(new Words("refunds"));

        assertThat(CharterHistoryText.of(erased)).contains("\n3   30 Dec 2026, 09:05   Maya   2 charters   50% → 100%       45% → 90%     better   reason erased\n");
        assertThat(CharterHistoryText.of(erased, 3)).isEqualTo("""
                Change 3, 30 Dec 2026, 09:05, Maya, with the assistant

                Why this was changed was erased.

                     Sales: what it said after this change was erased
                     Billing: what it said after this change was erased

                Erased: tested with 10 questions, with the old and the new charters:
                      50% → 100%   reached the right position
                      45% → 90%    reached nobody else
                       0% → 100%   of those for agents have their answer in the charter
                     Better. Asked with small.""");
        assertThat(CharterHistoryText.of(erased, 5)).contains("\n     Sales: what it said before this change was erased\n     Sales, answers\n       + prices\n",
                "\n     Billing has no charter any more.\n");
    }

    @Test
    void oneChangeWithEverythingAboutIt() {
        assertThat(CharterHistoryText.of(history, 3)).isEqualTo("""
                Change 3, 30 Dec 2026, 09:05, Maya, with the assistant

                refunds: Billing answers

                     Sales, answers
                       - prices, refunds
                       + prices
                     Sales, leaves to others
                       + refunds (Billing)
                     Billing, answers
                       + refunds
                     Billing, knows
                       + As of today: / 14 days

                Refunds: tested with 10 questions, with the old and the new charters:
                      50% → 100%   reached the right position
                      45% → 90%    reached nobody else
                       0% → 100%   of those for agents have their answer in the charter
                     Better. Asked with small.""");
        assertThat(CharterHistoryText.of(history, 1)).contains("Change 1, 28 Dec 2026, 09:05, Maya, by hand\n\nfirst version\n",
                "\nTested with 12 questions of a review, after the change:\n      92%   reached the right position\n      71%   reached nobody else\n     Asked with small.");
        assertThat(CharterHistoryText.of(history, 4)).contains(", Tom, restored\n", "\nNot tested.");
    }

    @Test
    void aPositionThatIsGoneIsSaid() {
        CharterHistory gone = history.withEdits(Map.of("Billing", prices), new Run(AT.plusDays(9), "Tom"));

        assertThat(CharterHistoryText.of(gone, 5)).contains("     Sales has no charter any more. It had:\n       - prices, refunds\n");
    }

    @Test
    void severalEditsThatWereOnlyTestedOneByOneHaveNoCommonNumbers() {
        Tests one = new Tests("refunds", "small", 4, share(0, 1), share(0, 1), Optional.empty(), Optional.of("better"));
        Tests other = new Tests("orders", "small", 5, share(1, 1), share(0.5, 1), Optional.empty(), Optional.of("can't tell"));
        CharterHistory both = history.withAssistant(Map.of("Sales", new Charter("all", Optional.empty(), Optional.empty())), new Run(AT.plusDays(9), "Tom"),
                List.of("refunds: Sales answers", "orders: Sales answers"), List.of(one, other));

        assertThat(CharterHistoryText.of(both).lines().skip(1).findFirst().orElseThrow()).contains("one by one").endsWith("refunds: Sales answers; orders: Sales answers")
                .doesNotContain("%");
        assertThat(CharterHistoryText.of(both, 5)).contains("Refunds: tested with 4 questions, ", "Orders: tested with 5 questions, ");
    }

    @Test
    void anEditByHandShowsHowItCompares() {
        CharterHistory edited = history.withEdits(Map.of("Sales", new Charter("offers", Optional.empty(), Optional.empty())), new Run(AT.plusDays(6), "Tom"))
                .withComparison(5, new Tests(Tests.editsSince(4), "small", 14, share(1, 0.5), share(0.9, 0.45), Optional.empty(), Optional.of("worse")));

        assertThat(CharterHistoryText.of(edited)).contains("\n5   3 Jan 2027, 09:05    Tom    2 charters   100% → 50%       90% → 45%     worse    edited by hand\n");
        assertThat(CharterHistoryText.of(edited, 5)).endsWith("""

                Edits by hand since change 4: tested with 14 questions, with the old and the new charters:
                     100% → 50%    reached the right position
                      90% → 45%    reached nobody else
                     Worse. Asked with small.""");
    }

    @Test
    void aNameOnTwoLinesStaysInItsRow() {
        CharterHistory odd = CharterHistory.EMPTY.withEdits(Map.of("Sales", prices), new Run(AT, "Maya\nBerg"));

        assertThat(CharterHistoryText.of(odd)).contains("Maya / Berg   1 charter");
    }

    @Test
    void aReviewAndAnEditInTheSameRunAreToldApart() {
        Run run = new Run(AT.plusDays(9), "Tom");
        Tests review = new Tests("review", "small", 12, new Share(OptionalDouble.empty(), 0.5), new Share(OptionalDouble.empty(), 0.4), Optional.empty(), Optional.empty());
        CharterHistory both = CharterHistory.EMPTY.withAssistant(Map.of("Sales", prices), run, List.of("first charters: Sales"), List.of()).withReview(review)
                .withAssistant(Map.of("Sales", new Charter("all", Optional.empty(), Optional.empty())), run, List.of("Refunds: Sales answers"),
                        List.of(new Tests("refunds", "small", 1, share(0, 1), share(0, 1), Optional.empty(), Optional.of("better"))));

        assertThat(CharterHistoryText.of(both, 1)).contains("Tested with 12 questions of a review, before the last step of this run:", "Refunds: tested with 1 question, ");
        assertThat(CharterHistoryText.of(both)).contains("0% → 100%").doesNotContain("50%");

        CharterHistory facts = CharterHistory.EMPTY.withAssistant(Map.of("Sales", prices), run, List.of("first charters: Sales"), List.of()).withReview(review)
                .withAssistant(Map.of("Sales", new Charter("", Optional.empty(), Optional.of("facts"))), run, List.of("Sales can answer: Who?"), List.of());
        assertThat(CharterHistoryText.of(facts, 1)).contains("before the last step of this run:").contains("     Sales, knows\n       + facts\n").doesNotContain("Sales, answers");
        assertThat(CharterHistoryText.of(facts)).as("nobody has measured these charters").doesNotContain("50%");
    }

    private CharterHistory history() {
        Map<String, Charter> first = new LinkedHashMap<>();
        first.put("Sales", new Charter("prices, refunds", Optional.empty(), Optional.empty()));
        first.put("Lab", new Charter("test", Optional.empty(), Optional.empty()));
        Map<String, Charter> second = new LinkedHashMap<>(first);
        second.remove("Lab");
        Map<String, Charter> third = new LinkedHashMap<>();
        third.put("Sales", new Charter("prices", Optional.of("refunds (Billing)"), Optional.empty()));
        third.put("Billing", new Charter("refunds", Optional.empty(), Optional.of("As of today:\n14 days")));
        CharterHistory three = CharterHistory.EMPTY.withEdits(first, new Run(AT, "Maya"))
                .withReview(new Tests("review", "small", 12, new Share(OptionalDouble.empty(), 0.92), new Share(OptionalDouble.empty(), 0.71), Optional.empty(), Optional.empty()))
                .withEdits(second, new Run(AT.plusDays(1), "Tom"))
                .withAssistant(third, new Run(AT.plusDays(2), "Maya"), List.of("refunds: Billing answers"),
                        List.of(new Tests("refunds", "small", 10, share(0.5, 1), share(0.45, 0.9), Optional.of(share(0, 1)), Optional.of("better"))));
        return three.restore(1, third, new Run(AT.plusDays(5), "Tom")).history();
    }

    private static Share share(double before, double after) {
        return new Share(OptionalDouble.of(before), after);
    }
}
