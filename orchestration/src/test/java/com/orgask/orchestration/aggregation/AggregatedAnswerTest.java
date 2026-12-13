package com.orgask.orchestration.aggregation;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.orgask.core.SensitivityLabel;
import com.orgask.orchestration.ClaimDraft;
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
}
