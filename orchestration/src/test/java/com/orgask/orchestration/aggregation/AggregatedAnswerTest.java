package com.orgask.orchestration.aggregation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.orgask.core.SensitivityLabel;
import com.orgask.orchestration.ClaimDraft;
import com.orgask.orchestration.Gap;
import java.util.List;
import org.junit.jupiter.api.Test;

class AggregatedAnswerTest {

    private static final ClaimDraft CLAIM = new ClaimDraft("x", SensitivityLabel.INTERNAL, List.of(), List.of(), List.of());

    @Test
    void aConflictMustPointAtAClaimOfTheAnswer() {
        assertThatThrownBy(() -> new AggregatedAnswer("answer", "x", List.of(CLAIM), List.of(new Conflict(1, 0.5))))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void aConflictsConfidenceIsBetweenZeroAndOne() {
        assertThatThrownBy(() -> new Conflict(0, 1.01)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new Conflict(0, -0.01)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new Conflict(0, Double.NaN)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void ownGapsComeFirstAndMakeAFullAnswerPartial() {   // ADR-0024 AC15
        Gap below = new Gap("Sales", Gap.Reason.TIMED_OUT, "");
        Gap own = new Gap("CEO", Gap.Reason.NOT_ASKED, "who orders the laptops?");

        AggregatedAnswer full = new AggregatedAnswer("answer", "Ready.", List.of()).withOwnGaps(List.of(own));
        AggregatedAnswer partial = new AggregatedAnswer("partial", "Ready.", List.of(), List.of(), List.of(below))
                .withOwnGaps(List.of(own));

        assertThat(full.kind()).isEqualTo("partial");
        assertThat(full.gaps()).containsExactly(own);
        assertThat(partial.kind()).isEqualTo("partial");
        assertThat(partial.gaps()).containsExactly(own, below);
    }

    @Test
    void nobodyAnsweringStaysADeclineAndNoOwnGapsChangeNothing() {   // ADR-0024 AC16, AC17
        Gap own = new Gap("CEO", Gap.Reason.NOT_ASKED, "who orders the laptops?");
        AggregatedAnswer declined = new AggregatedAnswer("declined", "No answers.", List.of());
        AggregatedAnswer full = new AggregatedAnswer("answer", "Ready.", List.of());

        assertThat(declined.withOwnGaps(List.of(own)).kind()).isEqualTo("declined");
        assertThat(declined.withOwnGaps(List.of(own)).gaps()).containsExactly(own);
        assertThat(full.withOwnGaps(List.of())).isEqualTo(full);
    }
}
