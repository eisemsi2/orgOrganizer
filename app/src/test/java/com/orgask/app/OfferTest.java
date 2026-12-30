package com.orgask.app;

import static org.assertj.core.api.Assertions.assertThat;

import com.orgask.orchestration.charters.Comparison;
import com.orgask.orchestration.charters.Edit;
import com.orgask.orchestration.charters.Score;
import com.orgask.orchestration.charters.Score.Pair;
import com.orgask.orchestration.charters.Suggestion;
import com.orgask.orchestration.charters.Suggestions;
import com.orgask.orchestration.charters.Suggestions.Together;
import com.orgask.orchestration.charters.Suggestions.Tried;
import com.orgask.orchestration.charters.Usage;
import com.orgask.orchestration.charters.Verdict;
import com.orgask.setup.CharterChange.Share;
import java.util.List;
import java.util.Optional;
import java.util.OptionalDouble;
import org.junit.jupiter.api.Test;

/** What a person can pick, with the numbers that a person sees and those of the tests. */
class OfferTest {

    @Test
    void numbersAreTheOnesThatAPersonSees() {
        Suggestion worse = suggestion("a");
        Suggestion unclear = suggestion("b");
        Suggestion better = suggestion("c");
        Suggestion other = suggestion("d");
        Suggestions suggestions = new Suggestions(List.of(tried(worse, Verdict.WORSE), tried(unclear, Verdict.CANNOT_TELL), tried(better, Verdict.BETTER),
                tried(other, Verdict.BETTER)), Optional.of(new Together(List.of(unclear, better), comparison(Verdict.BETTER))), List.of(), List.of(), List.of(), List.of(),
                new Usage(1, new com.orgask.llm.TokenUsage(1, 1, 0)));

        Offer offer = Offer.read(Offer.code(Offer.of(suggestions, "small")));

        assertThat(offer.offered()).extracting(one -> one.suggestion().topic()).as("better ones first, worse ones never").containsExactly("c", "d", "b");
        assertThat(offer.together().orElseThrow().numbers()).containsExactlyInAnyOrder(3, 1);
        assertThat(offer.tests(List.of(1, 3))).singleElement().satisfies(tests -> {
            assertThat(tests.about()).isEqualTo("b, c");
            assertThat(tests.questions()).isEqualTo(3);
            assertThat(tests.right()).isEqualTo(new Share(OptionalDouble.of(0.6667), 1));
            assertThat(tests.only()).isEqualTo(new Share(OptionalDouble.of(0.3333), 0.6667));
            assertThat(tests.answered()).as("only of those for agents").contains(new Share(OptionalDouble.of(0), 0.5));
            assertThat(tests.verdict()).contains("better");
            assertThat(tests.model()).isEqualTo("small");
        });
        assertThat(offer.tests(List.of(3, 2))).extracting(tests -> tests.about() + " " + tests.verdict().orElseThrow()).containsExactly("b can't tell", "d better");
    }

    @Test
    void aTestOfAllThatWasNeverFinishedSaysNothing() {
        Suggestion one = suggestion("a");
        Suggestion other = suggestion("b");
        Comparison none = new Comparison(Verdict.CANNOT_TELL, List.of(), List.of(), List.of(), List.of());
        Suggestions suggestions = new Suggestions(List.of(tried(one, Verdict.BETTER), tried(other, Verdict.BETTER)), Optional.of(new Together(List.of(one, other), none)),
                List.of(), List.of(), List.of(), List.of(), new Usage(1, new com.orgask.llm.TokenUsage(1, 1, 0)));

        assertThat(Offer.of(suggestions, "small").tests(List.of(1, 2))).extracting(tests -> tests.about()).containsExactly("a", "b");
    }

    private static Tried tried(Suggestion suggestion, Verdict verdict) {
        return new Tried(suggestion, List.of(), comparison(verdict), List.of());
    }

    private static Suggestion suggestion(String topic) {
        return new Suggestion(1, topic, "Sales", List.of(new Edit("Sales", Edit.Part.ANSWERS, "", topic)));
    }

    private static Comparison comparison(Verdict verdict) {
        return new Comparison(verdict, List.of(
                new Score("one", "Sales", true, new Pair(0, 1), new Pair(0, 1), Optional.empty()),
                new Score("two", "Sales", false, new Pair(1, 1), new Pair(1, 1), Optional.empty()),
                new Score("three", "Bot", false, new Pair(1, 1), new Pair(0, 0), Optional.of(new Pair(0, 0.5)))), List.of(), List.of(), List.of());
    }
}
