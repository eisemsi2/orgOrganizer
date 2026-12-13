package com.orgask.orchestration.hold;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

class TimeoutActionTest {

    private static final String NODE = "VP Engineering";

    @Test
    void releaseMarkedSendsEverythingUpWithANote() {
        TimeoutAction.Release release = TimeoutAction.RELEASE_MARKED.apply(4, Set.of(0, 1, 3), NODE);

        assertThat(release.releasesAnswer()).isTrue();
        assertThat(release.keptClaims()).containsExactlyInAnyOrder(0, 1, 2, 3);
        assertThat(release.note()).contains("Not reviewed").contains(NODE);
    }

    @Test
    void withholdHeldSendsOnlyTheClaimsThatWerentHeld() {
        TimeoutAction.Release release = TimeoutAction.WITHHOLD_HELD.apply(4, Set.of(0, 1, 3), NODE);

        assertThat(release.releasesAnswer()).isTrue();
        assertThat(release.keptClaims()).containsExactly(2);
        assertThat(release.note()).contains("3 statements withheld pending review at " + NODE);
    }

    @Test
    void withholdHeldCountsASingleStatementInTheSingular() {
        assertThat(TimeoutAction.WITHHOLD_HELD.apply(2, Set.of(1), NODE).note())
                .contains("1 statement withheld pending review at " + NODE);
    }

    @Test
    void withholdHeldSendsNothingUpWhenEveryClaimWasHeld() {
        TimeoutAction.Release release = TimeoutAction.WITHHOLD_HELD.apply(2, Set.of(0, 1), NODE);

        assertThat(release.releasesAnswer()).isFalse();
        assertThat(release.keptClaims()).isEmpty();
    }

    @Test
    void withholdHeldWithNothingHeldReleasesEverythingMarked() {
        TimeoutAction.Release release = TimeoutAction.WITHHOLD_HELD.apply(3, Set.of(), NODE);

        assertThat(release).isEqualTo(TimeoutAction.RELEASE_MARKED.apply(3, Set.of(), NODE));
        assertThat(release.note()).doesNotContain("0 statements");
    }

    @Test
    void withholdAllSendsNothingUp() {
        TimeoutAction.Release release = TimeoutAction.WITHHOLD_ALL.apply(4, Set.of(0), NODE);

        assertThat(release.releasesAnswer()).isFalse();
        assertThat(release.keptClaims()).isEmpty();
        assertThat(release.note()).contains("Held for review at " + NODE).contains("not released");
    }

    @Test
    void heldClaimsOutsideTheAnswerAreRefused() {
        for (TimeoutAction action : TimeoutAction.values()) {
            assertThatThrownBy(() -> action.apply(2, Set.of(2), NODE)).isInstanceOf(IllegalArgumentException.class);
            assertThatThrownBy(() -> action.apply(2, Set.of(-1), NODE)).isInstanceOf(IllegalArgumentException.class);
        }
    }

    @Test
    void theStrictestActionWins() {
        assertThat(TimeoutAction.strictest(List.of(TimeoutAction.RELEASE_MARKED))).isEqualTo(TimeoutAction.RELEASE_MARKED);
        assertThat(TimeoutAction.strictest(List.of(TimeoutAction.WITHHOLD_HELD, TimeoutAction.RELEASE_MARKED)))
                .isEqualTo(TimeoutAction.WITHHOLD_HELD);
        assertThat(TimeoutAction.strictest(List.of(
                TimeoutAction.RELEASE_MARKED, TimeoutAction.WITHHOLD_ALL, TimeoutAction.WITHHOLD_HELD)))
                .isEqualTo(TimeoutAction.WITHHOLD_ALL);
    }

    @Test
    void thereIsNoStrictestOfNothing() {
        assertThatThrownBy(() -> TimeoutAction.strictest(List.of())).isInstanceOf(IllegalArgumentException.class);
    }
}
