package com.orgask.orchestration.hold;

import static com.orgask.orchestration.hold.HoldFixtures.BACKEND;
import static com.orgask.orchestration.hold.HoldFixtures.FRONTEND;
import static com.orgask.orchestration.hold.HoldFixtures.QA;
import static com.orgask.orchestration.hold.HoldFixtures.claim;
import static org.assertj.core.api.Assertions.assertThat;

import com.orgask.orchestration.aggregation.AggregatedAnswer;
import com.orgask.orchestration.aggregation.Conflict;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class HoldConditionTest {

    @Test
    void conflictDoesNotMatchAnAnswerWithoutConflicts() {
        assertThat(HoldCondition.CONFLICT.matches(HoldFixtures.calm())).isFalse();
        assertThat(HoldCondition.CONFLICT.heldClaims(HoldFixtures.calm())).isEmpty();
    }

    @Test
    void conflictMatchesWhateverTheModelsConfidence() {
        HoldInput unsure = new HoldInput(HoldFixtures.conflictedAnswer(), List.of(new Conflict(3, 0.05)));

        assertThat(HoldCondition.CONFLICT.matches(unsure)).isTrue();
    }

    @Test
    void conflictHoldsTheConflictAndBothSidesButNotUnrelatedClaims() {
        assertThat(HoldCondition.CONFLICT.heldClaims(HoldFixtures.conflicted())).containsExactlyInAnyOrder(0, 1, 3);
    }

    @Test
    void aMergedClaimCitingOneSideAlongsideOtherSourcesIsHeldToo() {
        // claim 1 merges QA's answer with Backend's: it carries one side of the disagreement, so it is held.
        AggregatedAnswer answer = new AggregatedAnswer("answer", "(text)", List.of(
                claim("The launch is on track.", FRONTEND),
                claim("Two blockers are open; Backend agrees.", QA, BACKEND),
                claim("Frontend says on track; QA says blockers.", FRONTEND, QA)));

        assertThat(HoldCondition.CONFLICT.heldClaims(new HoldInput(answer, List.of(new Conflict(2, 0.8)))))
                .containsExactlyInAnyOrder(0, 1, 2);
    }

    @Test
    void severalConflictsHoldTheUnionOfTheirClaims() {
        UUID design = UUID.randomUUID();
        UUID legal = UUID.randomUUID();
        AggregatedAnswer answer = new AggregatedAnswer("answer", "(text)", List.of(
                claim("On track.", FRONTEND),
                claim("Two blockers.", QA),
                claim("Logo approved.", design),
                claim("Logo not cleared.", legal),
                claim("Unrelated.", BACKEND),
                claim("Conflict about the launch.", FRONTEND, QA),
                claim("Conflict about the logo.", design, legal)));
        HoldInput input = new HoldInput(answer, List.of(new Conflict(5, 0.9), new Conflict(6, 0.7)));

        assertThat(HoldCondition.CONFLICT.heldClaims(input)).containsExactlyInAnyOrder(0, 1, 2, 3, 5, 6);
    }

    @Test
    void conflictKeepsAnswersGoingUpByDefaultWhenNobodyDecides() {
        assertThat(HoldCondition.CONFLICT.defaultOnTimeout()).isEqualTo(TimeoutAction.RELEASE_MARKED);
    }
}
