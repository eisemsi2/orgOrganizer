package com.orgask.orchestration.charters;

import static org.assertj.core.api.Assertions.assertThat;

import com.orgask.llm.TokenUsage;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalDouble;
import org.junit.jupiter.api.Test;

class ReviewTextTest {

    private static final Usage USED = new Usage(143, new TokenUsage(91_234, 22_000, 9_000));

    @Test
    void theNumbersThenWhatToLookAt() {
        Review review = new Review(5, List.of("Can we launch, and what does it cost?"), 0.8, 0.5, OptionalDouble.of(0.5),
                List.of(new Review.PositionResult("Sales", 3, 1, 0.5, List.of("Billing", "Support")),
                        new Review.PositionResult("Backend on-call", 2, 0.5, 0.5, List.of())),
                List.of(new Finding.Overlap(List.of("Billing", "Sales", "Support"), List.of(
                                new Finding.Shared("Who approves a refund?", "Sales", false, ordered("Billing", 4, "Support", 3), 5),
                                new Finding.Shared("Where is my invoice?", "Billing", true, Map.of("Sales", 5), 5))),
                        new Finding.Unnamed("Engineering", List.of(new Finding.Missed("Is it up?", "Backend on-call", 5, 5),
                                new Finding.Missed("When do we ship?", "Engineering", 3, 5))),
                        new Finding.AgentCannotAnswer("Backend on-call", List.of("Who is on call?")),
                        new Finding.TooThin("Support"),
                        new Finding.DifferentFacts("Sales", "within 14 days", "Support", "within 30 days"),
                        new Finding.TooDeep(List.of("Intern"), 4),
                        new Finding.KeptByManager("Engineering", List.of(new Finding.Missed("Is it up?", "Backend on-call", 4, 5))),
                        new Finding.Vacant(List.of("Legal", "Press"))),
                List.of("Stopped at the limit of 143 calls, so some questions were followed less often or not at all."), USED);

        assertThat(ReviewText.of(review, "muse-ember-1.1")).isEqualTo("""
                5 test questions. Nobody was asked.

                   80%  reached the right position
                   50%  reached nobody else
                   50%  of those for agents have their answer in the charter

                The questions are new in every review, so compare what it finds, not these numbers.

                                   questions  reached it  nobody else  also went to
                  Sales                    3        100%          50%  Billing, Support
                  Backend on-call          2         50%          50%

                8 things to look at

                1. Billing, Sales or Support: who should answer?
                     "Who approves a refund?"
                        meant for Sales, also went to Billing (4 of 5 times) and Support (3 of 5 times)
                     "Where is my invoice?"
                        meant for Billing, went to Sales (5 of 5 times) instead
                   Decide who does. In the charters of the others, add the topic to "leaves to others".

                2. The charter of Engineering doesn't name these topics clearly, so the questions get stuck.
                     "Is it up?"
                        meant for Backend on-call, didn't get there 5 of 5 times
                     "When do we ship?"
                        meant for Engineering, didn't get there 3 of 5 times
                   Name the topics under "answers". Whoever has reports also has to name what those answer.

                3. The agent of Backend on-call can't answer these from its charter.
                     "Who is on call?"
                   Add the facts to "knows", or let a person answer.

                4. The charter of Support names nothing that somebody could ask about.
                   Say in "answers" what people come to this position for.

                5. Sales and Support say different things.
                     Sales: "within 14 days"
                     Support: "within 30 days"
                   Keep the fact in one charter only.

                6. Questions asked at the top don't get as far as Intern.
                   They are passed on at most 4 levels down.

                7. Engineering keeps questions that a position below should answer.
                     "Is it up?"
                        meant for Backend on-call, kept 4 of 5 times
                   Keep these topics in its "answers", each with who answers it, like "refunds (Billing)".

                8. Nobody holds Legal or Press.
                   Questions that go there get no answer.

                Not counted, because they need several positions:
                     "Can we launch, and what does it cost?"

                Not checked:
                     Stopped at the limit of 143 calls, so some questions were followed less often or not at all.

                Used 143 calls to muse-ember-1.1: 91,000 tokens in and 22,000 out, about 1.4 cents.""");
    }

    @Test
    void nothingToLookAt() {
        Review review = new Review(1, List.of(), 1, 1, OptionalDouble.empty(),
                List.of(new Review.PositionResult("Sales", 1, 1, 1, List.of())), List.of(), List.of(), USED);

        assertThat(ReviewText.of(review, "muse-ember-1.1")).startsWith("1 test question. Nobody was asked.")
                .contains("Nothing to look at.").doesNotContain("agents").doesNotContain("Not counted");
    }

    @Test
    void aPositionWithoutQuestionsHasNoNumbers() {
        Review review = new Review(0, List.of(), 0, 0, OptionalDouble.empty(),
                List.of(new Review.PositionResult("Sales", 0, 0, 0, List.of())), List.of(new Finding.TooThin("Sales")), List.of(), USED);

        assertThat(ReviewText.of(review, "muse-ember-1.1")).startsWith("0 test questions.").doesNotContain("%")
                .contains("1 thing to look at");
    }

    @Test
    void theEstimateSaysWhereTheChartersGoAndWhatItCosts() {
        Estimate estimate = new Estimate(4, 12, 96, 288, new TokenUsage(81_400, 28_800, 0), 90, new TokenUsage(60_000, 40_000, 0), Optional.empty());

        assertThat(ReviewText.of(estimate, "muse-ember-1.1", "api.meta.ai")).isEqualTo("""
                4 positions, about 12 test questions. Nobody in your company is asked.
                Your charters go to your model provider, api.meta.ai.
                About 100 calls to muse-ember-1.1: 81,000 tokens in and 29,000 out, about 1.6 cents.
                If several positions get the same questions, you may be asked who should answer them.
                If other words can fix something, it suggests at most 5 changes and tests them. Each adds about 90 calls to muse-ember-1.1: 60,000 tokens in and 40,000 out, about 1.8 cents.
                It stops at 1,638 calls. Takes about a minute, and a minute more with changes.""");
    }

    @Test
    void theEstimateNamesWhatYouEditedAndWhatGoesToTheProviderForThat() {
        Estimate estimate = new Estimate(4, 12, 96, 288, new TokenUsage(81_400, 28_800, 0), 90, new TokenUsage(60_000, 40_000, 0),
                Optional.of(new Estimate.ForEdits(List.of("Support", "Billing"), 100, new TokenUsage(80_000, 45_000, 0))));

        assertThat(ReviewText.of(estimate, "muse-ember-1.1", "api.meta.ai")).contains("""
                about 1.6 cents.
                You edited Support and Billing by hand. It compares that with the charters from before, so the old text goes to your model provider, too.
                It adds about 100 calls to muse-ember-1.1: 80,000 tokens in and 45,000 out, about 2.1 cents.
                If several""").endsWith("It stops at 1,938 calls. Takes about a minute, and a minute more with changes.");
        assertThat(ReviewText.of(new Estimate(4, 12, 96, 288, TokenUsage.NONE, 90, TokenUsage.NONE, Optional.of(new Estimate.ForEdits(List.of("Support"), 900,
                TokenUsage.NONE))), "muse-ember-1.1", "api.meta.ai")).contains("the charter from before").contains("Takes about 3 minutes, and");
    }

    @Test
    void anotherModelsPriceIsNotGuessed() {
        assertThat(ReviewText.of(new Estimate(4, 12, 96, 288, new TokenUsage(81_400, 28_800, 0), 90, new TokenUsage(60_000, 40_000, 0), Optional.empty()), "my-model", "llm.acme.test"))
                .contains("29,000 out.\n").contains("40,000 out.\n").doesNotContain("cent");
    }

    @Test
    void aBigOrgTakesLonger() {
        assertThat(ReviewText.of(new Estimate(90, 270, 1800, 5400, TokenUsage.NONE, 300, TokenUsage.NONE, Optional.empty()), "my-model", "llm.acme.test"))
                .contains("About 1,800 calls").contains("It stops at 9,900 calls. Takes about 6 minutes, and 3 minutes more");
    }

    private static Map<String, Integer> ordered(String one, int times, String other, int otherTimes) {
        Map<String, Integer> map = new LinkedHashMap<>();
        map.put(one, times);
        map.put(other, otherTimes);
        return map;
    }
}
