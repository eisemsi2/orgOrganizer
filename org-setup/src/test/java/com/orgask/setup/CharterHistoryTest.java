package com.orgask.setup;

import static com.orgask.setup.CharterChange.How.ASSISTANT;
import static com.orgask.setup.CharterChange.How.HAND;
import static com.orgask.setup.CharterChange.How.RESTORE;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.orgask.core.Charter;
import com.orgask.setup.CharterChange.Share;
import com.orgask.setup.CharterChange.Tests;
import com.orgask.setup.CharterHistory.Run;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalDouble;
import org.junit.jupiter.api.Test;

/** ADR-0034: what becomes a change, and how to get back. */
class CharterHistoryTest {

    private static final Run MONDAY = new Run(OffsetDateTime.parse("2026-12-28T10:00:00+01:00"), "Maya");
    private static final Run TUESDAY = new Run(OffsetDateTime.parse("2026-12-29T10:00:00+01:00"), "Tom");
    private static final Tests REVIEW = new Tests("review", "small", 12, new Share(OptionalDouble.empty(), 0.9), new Share(OptionalDouble.empty(), 0.7),
            Optional.empty(), Optional.empty());

    private static final Tests EDIT = new Tests("tests", "small", 9, new Share(OptionalDouble.of(0.5), 0.9), new Share(OptionalDouble.of(0.4), 0.7),
            Optional.empty(), Optional.of("better"));
    private static final Tests HAND_EDIT = new Tests(Tests.editsSince(1), "small", 9, EDIT.right(), EDIT.only(), Optional.empty(), Optional.of("worse"));

    @Test
    void aFileWithoutAHistoryStartsWithItsFirstVersion() {
        CharterHistory history = CharterHistory.EMPTY.withEdits(charters("Sales", "prices", "Lab", ""), MONDAY);

        assertThat(history.changes()).containsExactly(new CharterChange(1, MONDAY.at(), "Maya", HAND, List.of("first version"),
                Map.of("Sales", Optional.of(charter("prices"))), List.of()));
        assertThat(CharterHistory.EMPTY.withEdits(charters("Sales", ""), MONDAY)).as("there is no charter yet").isEqualTo(CharterHistory.EMPTY);
    }

    @Test
    void whatWasEditedByHandIsAChangeOfItsOwn() {
        CharterHistory first = CharterHistory.EMPTY.withEdits(charters("Sales", "prices", "Lab", "tests", "Office", "mail"), MONDAY);

        CharterHistory second = first.withEdits(charters("Sales", "prices", "Lab", "tests, repairs", "Desk", "visitors"), TUESDAY);

        assertThat(second.changes()).hasSize(2);
        assertThat(second.changes().getLast()).isEqualTo(new CharterChange(2, TUESDAY.at(), "Tom", HAND, List.of("edited by hand"),
                Map.of("Lab", Optional.of(charter("tests, repairs")), "Desk", Optional.of(charter("visitors")), "Office", Optional.empty()), List.of()));
        assertThat(second.latest()).isEqualTo(charters("Sales", "prices", "Lab", "tests, repairs", "Desk", "visitors"));
        assertThat(second.after(1)).isEqualTo(charters("Sales", "prices", "Lab", "tests", "Office", "mail"));
        assertThat(second.withEdits(second.latest(), MONDAY)).as("nothing has changed").isEqualTo(second);
    }

    @Test
    void aPositionWhoseCharterWasTakenOutHasNoneAnyMore() {
        CharterHistory first = CharterHistory.EMPTY.withEdits(charters("Sales", "prices", "Lab", "tests"), MONDAY);

        CharterHistory second = first.withEdits(charters("Sales", "prices", "Lab", ""), TUESDAY);

        assertThat(second.changes().getLast().charters()).isEqualTo(Map.of("Lab", Optional.empty()));
        assertThat(second.restore(1, charters("Sales", "prices", "Lab", ""), TUESDAY).charters()).isEqualTo(charters("Lab", "tests"));
    }

    @Test
    void factsWithoutAnswersAreRecordedToo() {
        Charter facts = new Charter("", Optional.empty(), Optional.of("Returns take 14 days."));
        CharterHistory first = CharterHistory.EMPTY.withEdits(charters("Support", "returns"), MONDAY);

        CharterHistory after = first.restore(1, Map.of("Support", facts), TUESDAY).history();

        assertThat(after.after(2)).as("so that they can be brought back").isEqualTo(Map.of("Support", facts));
        assertThat(after.latest()).isEqualTo(charters("Support", "returns"));
    }

    @Test
    void aReviewBeforeTheLastStepOfARunDoesNotCountForWhatCameAfterIt() {
        CharterHistory drafted = CharterHistory.EMPTY.withAssistant(charters("Sales", "prices"), MONDAY, List.of("first charters: Sales"), List.of())
                .withReview(REVIEW);

        CharterHistory withFacts = drafted.withAssistant(charters("Sales", "prices, orders"), MONDAY, List.of("Sales can answer: Who?"), List.of());

        Tests earlier = new Tests(Tests.EARLIER_REVIEW, REVIEW.model(), REVIEW.questions(), REVIEW.right(), REVIEW.only(), REVIEW.answered(), REVIEW.verdict());
        assertThat(withFacts.changes()).singleElement().satisfies(change -> assertThat(change.tests()).containsExactly(earlier));
        assertThat(withFacts.withReview(REVIEW).changes().getLast().tests()).as("the next review is about these charters").containsExactly(earlier, REVIEW);
    }

    @Test
    void oneRunIsOneChange() {
        CharterHistory first = CharterHistory.EMPTY.withEdits(charters("Sales", "prices"), MONDAY);

        CharterHistory drafted = first.withAssistant(charters("Sales", "prices", "Lab", "tests"), TUESDAY, List.of("first charters: Lab"), List.of(EDIT));
        CharterHistory edited = drafted.withAssistant(charters("Sales", "prices, orders", "Lab", "tests"), TUESDAY, List.of("orders: Sales answers"), List.of());

        assertThat(edited.changes()).hasSize(2);
        assertThat(edited.changes().getLast()).isEqualTo(new CharterChange(2, TUESDAY.at(), "Tom", ASSISTANT,
                List.of("first charters: Lab", "orders: Sales answers"),
                Map.of("Sales", Optional.of(charter("prices, orders")), "Lab", Optional.of(charter("tests"))), List.of(EDIT)));

        Run later = new Run(TUESDAY.at().plusMinutes(5), "Tom");
        assertThat(edited.withAssistant(charters("Sales", "x", "Lab", "tests"), later, List.of("y"), List.of()).changes()).as("another run").hasSize(3);
        assertThat(edited.withAssistant(edited.latest(), later, List.of("nothing"), List.of())).as("nothing has changed").isEqualTo(edited);
    }

    @Test
    void editsByHandAreKeptApartFromWhatTheAssistantDoesInTheSameRun() {
        CharterHistory first = CharterHistory.EMPTY.withEdits(charters("Sales", "prices"), MONDAY);

        CharterHistory both = first.withEdits(charters("Sales", "prices, orders"), TUESDAY)
                .withAssistant(charters("Sales", "prices, orders, refunds"), TUESDAY, List.of("refunds: Sales answers"), List.of());

        assertThat(both.changes()).extracting(CharterChange::how).containsExactly(HAND, HAND, ASSISTANT);
        assertThat(both.after(2)).isEqualTo(charters("Sales", "prices, orders"));
    }

    @Test
    void whatTheReviewMeasuredBelongsToTheNewestChange() {
        CharterHistory first = CharterHistory.EMPTY.withEdits(charters("Sales", "prices"), MONDAY);

        CharterHistory tested = first.withReview(REVIEW);

        assertThat(tested.changes().getLast().tests()).containsExactly(REVIEW);
        assertThat(tested.withReview(new Tests("review", "small", 9, new Share(OptionalDouble.empty(), 0.1), new Share(OptionalDouble.empty(), 0.1), Optional.empty(),
                Optional.empty()))).as("a later review of the same charters asks other questions, so it doesn't replace the first").isEqualTo(tested);
        assertThat(CharterHistory.EMPTY.withReview(REVIEW)).isEqualTo(CharterHistory.EMPTY);
    }

    // ------------------------------------------------------------------ edits by hand that nobody has tested yet (ADR-0037)

    @Test
    void anEditByHandIsUntestedUntilItsResultIsThere() {
        CharterHistory first = CharterHistory.EMPTY.withEdits(charters("Sales", "prices", "Lab", "tests", "Office", "mail"), MONDAY);
        assertThat(first.untested()).as("a first version has nothing to compare with").isEmpty();

        CharterHistory edited = first.withEdits(charters("Sales", "prices", "Lab", "tests, repairs", "Desk", "visitors"), TUESDAY).withReview(REVIEW);

        assertThat(edited.untested()).as("only what had a charter before and has another one now; a review doesn't compare")
                .contains(new CharterHistory.Untested(1, 2, charters("Lab", "tests")));
        CharterHistory tested = edited.withComparison(2, HAND_EDIT);
        assertThat(tested.untested()).isEmpty();
        assertThat(tested.changes().getLast().tests()).containsExactly(REVIEW, HAND_EDIT);
        assertThat(tested.changes().getFirst()).isEqualTo(edited.changes().getFirst());
    }

    @Test
    void severalEditsInARowAreTestedTogether() {
        CharterHistory history = CharterHistory.EMPTY.withEdits(charters("Sales", "prices", "Lab", "tests"), MONDAY)
                .withAssistant(charters("Sales", "offers", "Lab", "tests"), MONDAY, List.of("x"), List.of(EDIT))
                .withEdits(charters("Sales", "offers", "Lab", "repairs"), TUESDAY)
                .withEdits(charters("Sales", "contracts", "Lab", "repairs, tests"), TUESDAY);

        assertThat(history.untested()).contains(new CharterHistory.Untested(2, 4, charters("Sales", "offers", "Lab", "tests")));
        assertThat(history.withComparison(4, HAND_EDIT).withEdits(charters("Sales", "contracts", "Lab", "x"), TUESDAY).untested())
                .as("only since the last test").contains(new CharterHistory.Untested(4, 5, charters("Lab", "repairs, tests")));
        assertThat(history.withEdits(charters("Sales", "offers", "Lab", "tests"), TUESDAY).untested()).as("all taken back").isEmpty();
    }

    @Test
    void firstChartersInBetweenDoNotHideAnEdit() {
        CharterHistory history = CharterHistory.EMPTY.withEdits(charters("Lab", "tests"), MONDAY)
                .withEdits(charters("Lab", "repairs"), TUESDAY)
                .withAssistant(charters("Lab", "repairs", "Desk", "visitors"), TUESDAY, List.of("first charters"), List.of());

        assertThat(history.untested()).contains(new CharterHistory.Untested(1, 2, charters("Lab", "tests")));
        assertThat(history.withComparison(2, HAND_EDIT).changes().get(1).tests()).containsExactly(HAND_EDIT);
        assertThat(history.withAssistant(charters("Lab", "offers", "Desk", "visitors"), TUESDAY, List.of("x"), List.of(EDIT)).untested())
                .as("what the assistant changed since would be compared as well").isEmpty();
    }

    @Test
    void aResultAlsoCoversTheEditsBeforeANewPosition() {
        CharterHistory history = CharterHistory.EMPTY.withEdits(charters("Lab", "tests"), MONDAY).withEdits(charters("Lab", "repairs"), TUESDAY)
                .withEdits(charters("Lab", "repairs", "Desk", "visitors"), TUESDAY);

        assertThat(history.untested()).contains(new CharterHistory.Untested(1, 3, charters("Lab", "tests")));
        assertThat(history.withComparison(3, HAND_EDIT).untested()).as("they were tested together").isEmpty();
    }

    /** You take it out so that a new one gets written. When you say yes to the test, nobody can tell you that the old one would be sent. */
    @Test
    void aCharterThatWasTakenOutIsNotComparedWithTheNewOne() {
        CharterHistory history = CharterHistory.EMPTY.withEdits(charters("Support", "ring Ida", "Lab", "tests"), MONDAY)
                .withEdits(charters("Lab", "repairs"), TUESDAY);
        CharterHistory.Untested lab = new CharterHistory.Untested(1, 2, charters("Lab", "tests"));
        assertThat(history.untested()).contains(lab);

        assertThat(history.withAssistant(charters("Support", "returns", "Lab", "repairs"), TUESDAY, List.of("first charters"), List.of()).untested()).contains(lab);
    }

    @Test
    void afterGoingBackOnlyNewEditsAreUntested() {
        CharterHistory history = CharterHistory.EMPTY.withEdits(charters("Lab", "tests"), MONDAY).withEdits(charters("Lab", "repairs"), TUESDAY);

        assertThat(history.restore(1, charters("Lab", "repairs"), TUESDAY).history().untested()).isEmpty();
    }

    @Test
    void whatWasErasedIsNotComparedWith() {
        CharterHistory history = CharterHistory.EMPTY.withEdits(charters("Support", "ring Ida", "Lab", "tests"), MONDAY)
                .withEdits(charters("Support", "returns", "Lab", "repairs"), TUESDAY).without(new Words("Ida"));

        assertThat(history.untested()).contains(new CharterHistory.Untested(1, 2, charters("Lab", "tests")));
        assertThat(CharterHistory.EMPTY.withEdits(charters("Support", "ring Ida"), MONDAY).withEdits(charters("Support", "returns"), TUESDAY)
                .without(new Words("Ida")).untested()).as("nothing is left to compare with").isEmpty();
    }

    @Test
    void theNameOfSuchATestIsNobodysWord() {
        CharterHistory history = CharterHistory.EMPTY.withEdits(charters("Lab", "tests"), MONDAY).withEdits(charters("Lab", "repairs"), TUESDAY)
                .withComparison(2, HAND_EDIT);

        assertThat(HAND_EDIT.about()).isEqualTo("edits by hand since change 1");
        assertThat(history.without(new Words("change"))).isEqualTo(history);
        assertThat(CharterHistoryText.saying(history, new Words("change"))).isEmpty();
    }

    @Test
    void restoringBringsBackChartersAsANewChange() {
        CharterHistory history = CharterHistory.EMPTY.withEdits(charters("Sales", "prices", "Office", "mail"), MONDAY)
                .withEdits(charters("Sales", "everything", "Office", "mail", "Lab", "tests"), TUESDAY)
                .withEdits(charters("Sales", "everything", "Lab", "tests"), new Run(TUESDAY.at().plusHours(1), "Tom"));

        CharterHistory.Restored restored = history.restore(1, history.latest(), new Run(TUESDAY.at().plusHours(2), "Maya"));

        assertThat(restored.charters()).as("only what has to change in the file").isEqualTo(charters("Sales", "prices"));
        assertThat(restored.stay()).as("came later").containsExactly("Lab");
        assertThat(restored.gone()).containsExactly("Office");
        assertThat(restored.history().changes()).hasSize(4);
        assertThat(restored.history().changes().getLast()).isEqualTo(new CharterChange(4, TUESDAY.at().plusHours(2), "Maya", RESTORE,
                List.of("back to change 1"), Map.of("Sales", Optional.of(charter("prices"))), List.of()));
        assertThat(restored.history().latest()).isEqualTo(charters("Sales", "prices", "Lab", "tests"));
    }

    @Test
    void editsThatNoChangeHasYetAreRecordedBeforeRestoring() {
        CharterHistory history = CharterHistory.EMPTY.withEdits(charters("Sales", "prices"), MONDAY);

        CharterHistory after = history.restore(1, charters("Sales", "prices, orders"), TUESDAY).history();

        assertThat(after.changes()).extracting(CharterChange::how).containsExactly(HAND, HAND, RESTORE);
        assertThat(after.after(2)).as("they can be brought back, too").isEqualTo(charters("Sales", "prices, orders"));
        assertThat(after.latest()).isEqualTo(charters("Sales", "prices"));
    }

    @Test
    void restoringWhatIsThereAlreadyChangesNothing() {
        CharterHistory history = CharterHistory.EMPTY.withEdits(charters("Sales", "prices"), MONDAY);

        CharterHistory.Restored restored = history.restore(1, history.latest(), TUESDAY);

        assertThat(restored.charters()).isEmpty();
        assertThat(restored.history()).isEqualTo(history);
        assertThat(history.has(1)).isTrue();
        assertThat(List.of(0, 2, -1)).noneMatch(history::has);
    }

    @Test
    void aCharterComesFromTheNewestChangeThatTouchedIt() {
        CharterHistory history = CharterHistory.EMPTY.withEdits(charters("Sales", "prices", "Lab", "tests"), MONDAY)
                .withEdits(charters("Sales", "everything", "Lab", "tests"), TUESDAY);

        assertThat(history.origin("Sales", charter("everything"))).contains(history.changes().get(1));
        assertThat(history.origin("Lab", charter("tests"))).contains(history.changes().get(0));
        assertThat(history.origin("Sales", charter("prices"))).as("that was an older one").isEmpty();
        assertThat(history.origin("Lab", charter("tests, repairs"))).as("edited since").isEmpty();
        assertThat(history.origin("Office", charter("mail"))).isEmpty();

        CharterHistory back = history.restore(1, history.latest(), new Run(TUESDAY.at().plusHours(1), "Maya")).history();
        assertThat(back.origin("Sales", charter("prices"))).contains(back.changes().get(2));
        CharterHistory gone = history.withEdits(charters("Sales", "everything"), new Run(TUESDAY.at().plusHours(1), "Maya"));
        assertThat(gone.origin("Lab", charter("tests"))).as("it had none any more").isEmpty();
    }

    @Test
    void erasingEmptiesEveryCharterThatSaysTheWords() {
        Charter phone = new Charter("returns", Optional.of("prices"), Optional.of("Ring Ida,\n  0151  234, at night."));
        CharterHistory history = CharterHistory.EMPTY.withEdits(charters("Support", "returns", "Lab", "tests"), MONDAY)
                .withEdits(Map.of("Support", phone, "Lab", charter("tests, repairs")), TUESDAY)
                .withEdits(charters("Support", "returns", "Lab", "tests"), new Run(TUESDAY.at().plusHours(1), "Maya"));

        CharterHistory erased = history.without(new Words(" ring IDA, 0151 234"));

        assertThat(erased.changes().get(1)).isEqualTo(new CharterChange(2, TUESDAY.at(), "Tom", HAND, List.of("edited by hand"),
                Map.of("Support", Optional.of(CharterChange.ERASED), "Lab", Optional.of(charter("tests, repairs"))), List.of()));
        assertThat(List.of(erased.changes().get(0), erased.changes().get(2))).containsExactly(history.changes().get(0), history.changes().get(2));
        assertThat(history.without(new Words("0151-234"))).as("nothing says exactly this").isEqualTo(history);
        assertThat(erased.latest()).isEqualTo(history.latest());
        assertThat(erased.withEdits(history.latest(), MONDAY)).as("so no edit comes up again").isEqualTo(erased);
    }

    @Test
    void wordsInAnyPartOfACharterCount() {
        for (Charter charter : List.of(charter("Ida"), new Charter("x", Optional.of("Ida"), Optional.empty()), new Charter("x", Optional.empty(), Optional.of("Ida")))) {
            assertThat(CharterHistory.EMPTY.withEdits(Map.of("Lab", charter), MONDAY).without(new Words("ida")).latest()).isEqualTo(Map.of("Lab", CharterChange.ERASED));
        }
    }

    @Test
    void whyAndByWhomIsErasedIfItSaysTheWordsToo() {
        Tests ofTopic = new Tests("Ida's shifts", "small", 9, EDIT.right(), EDIT.only(), Optional.empty(), EDIT.verdict());
        CharterHistory history = CharterHistory.EMPTY.withEdits(charters("Lab", "tests"), new Run(MONDAY.at(), "Ida Berg"))
                .withAssistant(charters("Lab", "tests, shifts"), TUESDAY, List.of("Ida's shifts: Lab answers", "x"), List.of(ofTopic, REVIEW));

        CharterHistory erased = history.without(new Words("Ida"));

        assertThat(erased.changes().get(0)).isEqualTo(new CharterChange(1, MONDAY.at(), "", HAND, List.of("first version"),
                Map.of("Lab", Optional.of(charter("tests"))), List.of()));
        assertThat(erased.changes().get(1)).isEqualTo(new CharterChange(2, TUESDAY.at(), "Tom", ASSISTANT, List.of(),
                Map.of("Lab", Optional.of(charter("tests, shifts"))),
                List.of(new Tests(Tests.ERASED, "small", 9, EDIT.right(), EDIT.only(), Optional.empty(), EDIT.verdict()), REVIEW)));
        assertThat(history.without(new Words("review"))).as("that's our own word for a test").isEqualTo(history);
        CharterHistory onlyTested = CharterHistory.EMPTY.withAssistant(charters("Lab", "tests"), MONDAY, List.of("x"), List.of(ofTopic));
        assertThat(CharterHistoryText.saying(onlyTested, new Words("Ida"))).containsExactly("why change 1 of 28 Dec 2026 was made: Ida's shifts");
    }

    @Test
    void anErasedCharterDoesNotComeBack() {
        CharterHistory history = CharterHistory.EMPTY.withEdits(charters("Support", "ring Ida", "Lab", "tests", "Office", "Ida's mail"), MONDAY)
                .withEdits(charters("Support", "returns", "Lab", "everything"), TUESDAY).without(new Words("Ida"));

        CharterHistory.Restored restored = history.restore(1, charters("Support", "returns", "Lab", "everything", "Desk", "visitors"), TUESDAY);

        assertThat(restored.charters()).as("the others do").isEqualTo(charters("Lab", "tests"));
        assertThat(restored.erased()).containsExactly("Support");
        assertThat(restored.stay()).containsExactly("Desk");
        assertThat(restored.gone()).containsExactly("Office");
        assertThat(restored.history().latest()).isEqualTo(charters("Support", "returns", "Lab", "tests", "Desk", "visitors"));
    }

    @Test
    void changesAreNumberedWithoutGaps() {
        CharterChange first = CharterHistory.EMPTY.withEdits(charters("Sales", "prices"), MONDAY).changes().getFirst();

        assertThatThrownBy(() -> new CharterHistory(List.of(first, first))).isInstanceOf(OrgFileException.class)
                .hasMessageContaining("line 2: change 2 is expected here, but it says 1");
    }

    private static Charter charter(String answers) {
        return new Charter(answers, Optional.empty(), Optional.empty());
    }

    /** Title, answers, title, answers, ... */
    private static Map<String, Charter> charters(String... all) {
        Map<String, Charter> charters = new java.util.LinkedHashMap<>();
        for (int i = 0; i < all.length; i += 2) {
            charters.put(all[i], charter(all[i + 1]));
        }
        return charters;
    }
}
