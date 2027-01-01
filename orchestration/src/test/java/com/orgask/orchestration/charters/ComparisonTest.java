package com.orgask.orchestration.charters;

import static org.assertj.core.api.Assertions.assertThat;

import com.orgask.orchestration.charters.Score.Pair;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

class ComparisonTest {

    private static final Pair ALWAYS = new Pair(1, 1);

    @Test
    void clearlyMoreQuestionsAboutTheTopicArriveIsBetter() {
        Comparison comparison = compare(together(topic(5, new Pair(0, 1)), topic(1, ALWAYS), others(10, ALWAYS)));

        assertThat(comparison.verdict()).isEqualTo(Verdict.BETTER);
        assertThat(comparison.lost()).isEmpty();
        assertThat(comparison.shakier()).isEmpty();
    }

    @Test
    void oneOrTwoMoreCanBeChance() {
        assertThat(compare(together(topic(2, new Pair(0, 1)), topic(4, ALWAYS))).verdict()).isEqualTo(Verdict.CANNOT_TELL);
        assertThat(compare(topic(6, ALWAYS)).verdict()).isEqualTo(Verdict.CANNOT_TELL);
    }

    @Test
    void halfOfThemIsNotEnoughBecauseQuestionsGoBackAndForthByThemselves() {
        assertThat(compare(together(topic(3, new Pair(0, 1)), topic(3, ALWAYS))).verdict()).isEqualTo(Verdict.CANNOT_TELL);
        assertThat(compare(together(topic(4, new Pair(0, 1)), topic(2, ALWAYS))).verdict()).isEqualTo(Verdict.BETTER);
    }

    @Test
    void threeQuestionsAreTooFewToSayBetter() {
        assertThat(compare(topic(3, new Pair(0, 1))).verdict()).isEqualTo(Verdict.CANNOT_TELL);
        assertThat(compare(topic(4, new Pair(0, 1))).verdict()).isEqualTo(Verdict.BETTER);
    }

    @Test
    void whatImprovedElsewhereIsNotWhatTheChangeIsFor() {
        assertThat(compare(together(topic(6, ALWAYS), others(6, new Pair(0, 1)))).verdict()).isEqualTo(Verdict.CANNOT_TELL);
    }

    @Test
    void aLostQuestionMakesItWorseHoweverMuchImproved() {
        Comparison comparison = Comparison.of(together(topic(6, new Pair(0, 1)), others(1, new Pair(1, 0))), score -> false, score -> false, false);

        assertThat(comparison.verdict()).isEqualTo(Verdict.WORSE);
        assertThat(comparison.lost()).containsExactly("other 0 of 1");
        assertThat(comparison.shakier()).as("named once").isEmpty();
    }

    @Test
    void whatArrivesWhenAskedAgainIsShakyAndNotLost() {
        Comparison comparison = Comparison.of(together(topic(6, new Pair(0, 1)), others(1, new Pair(1, 0)), others(9, ALWAYS)),
                score -> true, score -> false, false);

        assertThat(comparison.verdict()).isEqualTo(Verdict.BETTER);
        assertThat(comparison.lost()).isEmpty();
        assertThat(comparison.shakier()).containsExactly("other 0 of 1");
    }

    @Test
    void onlyWhatLooksLostIsAskedAgain() {
        List<String> again = new ArrayList<>();
        Comparison.of(together(topic(1, new Pair(0, 0)), others(1, new Pair(1, 0)),
                together(others(2, new Pair(1, 0.5)), others(3, new Pair(0.5, 0)))), score -> again.add(score.question()), score -> true, false);

        assertThat(again).containsExactly("other 0 of 1");
    }

    @Test
    void anAnswerThatIsGoneMakesItWorse() {
        Score fine = new Score("fine", "Support", false, ALWAYS, ALWAYS, Optional.of(ALWAYS));
        Score gone = new Score("gone", "Support", false, ALWAYS, ALWAYS, Optional.of(new Pair(1, 0)));

        Comparison comparison = Comparison.of(List.of(fine, gone), score -> true, score -> false, false);

        assertThat(comparison.verdict()).isEqualTo(Verdict.WORSE);
        assertThat(comparison.gone()).containsExactly("gone");
    }

    @Test
    void anEditByHandCanBeAboutFacts() {
        List<Score> facts = IntStream.range(0, 4).mapToObj(i -> new Score("fact " + i, "Support", true, ALWAYS, ALWAYS, Optional.of(new Pair(0, 1)))).toList();
        List<Score> elsewhere = facts.stream().map(score -> new Score(score.question(), "Support", false, ALWAYS, ALWAYS, score.answered())).toList();

        assertThat(Comparison.of(facts, score -> true, score -> true, true).verdict()).isEqualTo(Verdict.BETTER);
        assertThat(compare(facts).verdict()).as("a suggestion is about who gets the questions").isEqualTo(Verdict.CANNOT_TELL);
        assertThat(Comparison.of(elsewhere, score -> true, score -> true, true).verdict()).as("not what the edit is for").isEqualTo(Verdict.CANNOT_TELL);
    }

    @Test
    void anEditByHandCanMakeTwoPositionsGetTheSameQuestions() {
        List<Score> both = IntStream.range(0, 6).mapToObj(i -> new Score("refund " + i, "Support", true, new Pair(0, 1), new Pair(0, 0), Optional.empty())).toList();

        assertThat(Comparison.of(both, score -> true, score -> true, true).verdict()).isEqualTo(Verdict.CANNOT_TELL);
        assertThat(Comparison.of(topic(6, new Pair(0, 1)), score -> true, score -> true, true).verdict()).isEqualTo(Verdict.BETTER);
    }

    @Test
    void manyThatGotALittleWorseAreWorseWithoutALostOne() {
        Comparison comparison = compare(together(topic(6, new Pair(0, 1)), others(8, new Pair(1, 0.5))));

        assertThat(comparison.lost()).isEmpty();
        assertThat(comparison.verdict()).as("topic and others together: 6 up, 8 half down").isNotEqualTo(Verdict.WORSE);
        assertThat(compare(together(topic(6, ALWAYS), others(8, new Pair(1, 0.5)))).verdict()).isEqualTo(Verdict.WORSE);
        assertThat(comparison.shakier()).hasSize(8);
    }

    @Test
    void onlyWhatImprovedSomethingIsOffered() {
        assertThat(compare(together(topic(1, new Pair(0, 0.5)), topic(5, new Pair(0, 0)))).offered()).as("a little").isTrue();
        assertThat(compare(topic(6, new Pair(0, 0))).offered()).as("still never arrives").isFalse();
        assertThat(compare(topic(6, ALWAYS)).offered()).as("always arrived").isFalse();
        assertThat(compare(together(topic(1, new Pair(0, 1)), topic(1, new Pair(1, 0)))).offered()).as("one up, one down").isFalse();
        assertThat(compare(others(6, new Pair(0, 1))).offered()).as("not tested: no question about the topic").isFalse();
        assertThat(Comparison.of(together(topic(6, new Pair(0, 1)), others(1, new Pair(1, 0))), score -> false, score -> false, false).offered())
                .as("worse").isFalse();
    }

    @Test
    void oneQuestionThatWobblesIsNotWorseOnAverage() {
        Score wobbles = new Score("w", "Support", false, ALWAYS, ALWAYS, Optional.of(new Pair(1, 0.5)));

        Comparison comparison = compare(together(topic(6, new Pair(0, 1)), List.of(wobbles)));

        assertThat(comparison.verdict()).isEqualTo(Verdict.BETTER);
        assertThat(comparison.shakier()).as("but it's named").containsExactly("w");
        assertThat(compare(others(3, new Pair(1, 0.5))).verdict()).isEqualTo(Verdict.CANNOT_TELL);
        assertThat(compare(others(4, new Pair(1, 0.5))).verdict()).isEqualTo(Verdict.WORSE);
    }

    @Test
    void anUnfinishedTestIsNeverBetter() {
        assertThat(compare(topic(6, new Pair(0, 1))).unfinished().verdict()).isEqualTo(Verdict.CANNOT_TELL);
        assertThat(compare(others(6, new Pair(1, 0.5))).unfinished().verdict()).isEqualTo(Verdict.WORSE);
    }

    @Test
    void withoutQuestionsNobodyCanTell() {
        assertThat(compare(List.of()).verdict()).isEqualTo(Verdict.CANNOT_TELL);
    }

    private static Comparison compare(List<Score> scores) {
        return Comparison.of(scores, score -> true, score -> true, false);
    }

    private static List<Score> topic(int count, Pair pair) {
        return scores("topic", true, count, pair);
    }

    private static List<Score> others(int count, Pair pair) {
        return scores("other", false, count, pair);
    }

    private static List<Score> scores(String name, boolean topic, int count, Pair pair) {
        return IntStream.range(0, count).mapToObj(i -> new Score("%s %d of %d".formatted(name, i, count), "Support", topic, pair, pair,
                Optional.empty())).toList();
    }

    private static List<Score> together(List<Score> one, List<Score> two) {
        return Stream.concat(one.stream(), two.stream()).toList();
    }

    private static List<Score> together(List<Score> one, List<Score> two, List<Score> three) {
        return together(together(one, two), three);
    }
}
