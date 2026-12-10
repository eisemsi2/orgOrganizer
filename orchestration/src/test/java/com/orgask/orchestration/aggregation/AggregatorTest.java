package com.orgask.orchestration.aggregation;

import static org.assertj.core.api.Assertions.assertThat;

import com.orgask.core.SensitivityLabel;
import com.orgask.orchestration.StoredClaim;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class AggregatorTest {

    private final Aggregator aggregator = new Aggregator();

    @Test
    void allChildrenAnsweredIsAnAnswer() {
        StoredClaim claim = claim("4 weeks", SensitivityLabel.CONFIDENTIAL, List.of("hr"));
        AggregatedAnswer result = aggregator.aggregate(List.of(
                answered("Backend", "About 4 weeks.", claim),
                answered("Frontend", "Done.")));

        assertThat(result.kind()).isEqualTo("answer");
        assertThat(result.text()).contains("Answers from 2 of 2 nodes").contains("- Backend: About 4 weeks.")
                .doesNotContain("No answer from");
        assertThat(result.claims()).singleElement().satisfies(c -> {
            assertThat(c.text()).isEqualTo("4 weeks");
            assertThat(c.label()).isEqualTo(SensitivityLabel.CONFIDENTIAL);
            assertThat(c.categories()).containsExactly("hr");
            assertThat(c.derivedFrom()).containsExactly(claim.id());
        });
    }

    @Test
    void missingChildrenMakeItPartialAndAreNamed() {
        AggregatedAnswer result = aggregator.aggregate(List.of(
                answered("Backend", "About 4 weeks."),
                new ChildResult("Sales", "timed_out", Optional.empty(), List.of()),
                new ChildResult("Legal", "declined", Optional.of("not our area"), List.of())));

        assertThat(result.kind()).isEqualTo("partial");
        assertThat(result.text()).contains("Answers from 1 of 3 nodes")
                .contains("- Sales (no answer before the deadline)")
                .contains("- Legal (declined: not our area)");
    }

    @Test
    void nobodyAnsweredIsADecline() {
        AggregatedAnswer result = aggregator.aggregate(List.of(
                new ChildResult("Sales", "timed_out", Optional.empty(), List.of())));

        assertThat(result.kind()).isEqualTo("declined");
        assertThat(result.text()).startsWith("No answers.");
        assertThat(result.claims()).isEmpty();
    }

    @Test
    void multiLineAnswersStayInsideTheirBullet() {
        AggregatedAnswer result = aggregator.aggregate(List.of(answered("Backend", "line one\nline two")));
        assertThat(result.text()).contains("- Backend: line one\n  line two");
    }

    private static ChildResult answered(String title, String answer, StoredClaim... claims) {
        return new ChildResult(title, "answer", Optional.of(answer), List.of(claims));
    }

    private static StoredClaim claim(String text, SensitivityLabel label, List<String> categories) {
        return new StoredClaim(UUID.randomUUID(), text, label, categories);
    }

}
