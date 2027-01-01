package com.orgask.orchestration.charters;

import static org.assertj.core.api.Assertions.assertThat;

import com.orgask.orchestration.charters.Edits.Moved;
import com.orgask.orchestration.charters.Score.Pair;
import java.util.List;
import java.util.Optional;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

/** ADR-0037: what a person reads about their edits. */
class EditsTextTest {

    private static final Pair ALWAYS = new Pair(1, 1);
    private static final Pair NOW = new Pair(0, 1);
    private static final Pair NO_MORE = new Pair(1, 0);

    @Test
    void aBetterEditWithWhatMovedAlong() {
        Edits edits = new Edits(List.of("Support", "Billing"), new Comparison(Verdict.BETTER, List.of(score("a", true, NOW, NOW, Optional.empty()),
                score("b", true, ALWAYS, NOW, Optional.of(NOW)), score("c", false, ALWAYS, ALWAYS, Optional.empty())), List.of(), List.of(), List.of()),
                List.of(new Moved("a", "Billing"), new Moved("x", "Desk"), new Moved("b", "Billing")), List.of(new Moved("c", "Sales")), List.of(), true);

        assertThat(EditsText.of(edits, 4)).isEqualTo("""
                Your edits by hand since change 4: Support and Billing

                   BETTER: 3 test questions, 3 of them about what you edited. Those that another charter claims as well (1) don't make it better. With the charters before and now:
                   67% → 100%  reached the right position
                   33% → 100%  reached nobody else
                   0% → 100%  of those for agents have their answer in the charter
                     Now goes to Billing, as the charters say:
                       "a"
                       "b"
                     Now goes to Desk, as the charters say:
                       "x"
                     Sales answers this as well, by its charter:
                       "c"
                """);
    }

    @Test
    void aWorseEditNamesTheQuestionsAndLeavesTheDecisionToYou() {
        Edits edits = new Edits(List.of("Support"), new Comparison(Verdict.WORSE, List.of(score("a", true, NO_MORE, NO_MORE, Optional.empty())),
                List.of("a"), List.of(), List.of()), List.of(), List.of(), List.of("Some questions about your edits: no JSON"), false);

        assertThat(EditsText.of(edits, 1)).isEqualTo("""
                Your edits by hand since change 1: Support

                   WORSE: 1 test question, 1 of them about what you edited. With the charters before and now:
                   100% → 0%  reached the right position
                   100% → 0%  reached nobody else
                     No longer reaches its position:
                       "a"
                   If you wanted that, leave it as it is.
                   Not checked:
                     Some questions about your edits: no JSON
                """);
    }

    @Test
    void afterAWideEditThreeExamplesAreEnough() {
        List<Moved> many = IntStream.rangeClosed(1, 5).mapToObj(i -> new Moved("q" + i, "Billing")).toList();
        Edits edits = new Edits(List.of("Support"), new Comparison(Verdict.CANNOT_TELL, List.of(score("a", true, ALWAYS, ALWAYS, Optional.empty())),
                List.of(), List.of(), List.of()), many, many.subList(0, 4), List.of(), true);

        assertThat(EditsText.of(edits, 1)).endsWith("""
                     Now goes to Billing, as the charters say:
                       "q1"
                       "q2"
                       "q3"
                       and 2 more
                     Billing answers this as well, by its charter:
                       "q1"
                       "q2"
                       "q3"
                       and 1 more
                """);
    }

    @Test
    void theSameInOtherWords() {
        Edits edits = new Edits(List.of("Support"), new Comparison(Verdict.CANNOT_TELL, List.of(score("a", false, ALWAYS, ALWAYS, Optional.empty())),
                List.of(), List.of(), List.of()), List.of(), List.of(), List.of(), true);

        assertThat(EditsText.of(edits, 1)).contains("   CAN'T TELL: 1 test question, none of them about what you edited. With");
    }

    @Test
    void withoutQuestionsThereIsNoVerdict() {
        Edits edits = new Edits(List.of("Support"), new Comparison(Verdict.CANNOT_TELL, List.of(), List.of(), List.of(), List.of()), List.of(), List.of(),
                List.of("Stopped at the limit of 3 calls."), false);

        assertThat(EditsText.of(edits, 1)).isEqualTo("""
                Your edits by hand since change 1: Support

                   Not tested, because there was no question that the charters before and now could be compared with.
                   Not checked:
                     Stopped at the limit of 3 calls.
                   Part of this test is missing, so the next run does it again.
                """);
        assertThat(edits.tested()).isFalse();
        assertThat(edits.settled()).isFalse();
        assertThat(new Edits(edits.titles(), edits.comparison(), List.of(), List.of(), List.of(), true).settled()).as("nothing was compared").isFalse();
    }

    @Test
    void withSomethingMissingOnlyALossIsSettled() {
        List<Score> scores = List.of(score("a", true, ALWAYS, ALWAYS, Optional.empty()));
        for (Verdict verdict : Verdict.values()) {
            Comparison comparison = new Comparison(verdict, scores, List.of(), List.of(), List.of());
            assertThat(new Edits(List.of("Support"), comparison, List.of(), List.of(), List.of(), true).settled()).isTrue();
            Edits missing = new Edits(List.of("Support"), comparison, List.of(), List.of(), List.of(), false);
            assertThat(missing.settled()).isEqualTo(verdict == Verdict.WORSE);
            assertThat(EditsText.of(missing, 1).endsWith("   Part of this test is missing, so the next run does it again.\n")).isEqualTo(verdict != Verdict.WORSE);
        }
    }

    private static Score score(String question, boolean topic, Pair right, Pair only, Optional<Pair> answered) {
        return new Score(question, "Support", topic, right, only, answered);
    }
}
