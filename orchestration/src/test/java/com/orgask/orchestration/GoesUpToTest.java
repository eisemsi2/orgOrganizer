package com.orgask.orchestration;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** ADR-0025 §8c: where a held answer goes, with positions the reviewer may not see left unnamed. */
class GoesUpToTest {

    private static final UUID VP_ENG = UUID.randomUUID();
    private static final UUID PRIVATE_COUNCIL = UUID.randomUUID();
    private static final UUID CEO = UUID.randomUUID();

    @Test
    void listsThePositionsUpToTheOriginAndTheAsker() {
        GoesUpTo path = GoesUpTo.of(List.of(new GoesUpTo.Position(VP_ENG, "VP Engineering"),
                new GoesUpTo.Position(CEO, "CEO")), "Maya", Set.of(VP_ENG, CEO)::contains);

        assertThat(path.positions()).containsExactly("VP Engineering", "CEO");
        assertThat(path.asker()).isEqualTo("Maya");
        assertThat(path.note()).contains("view the case");
    }

    @Test
    void aPositionTheReviewerCannotSeeIsNotNamed() {
        GoesUpTo path = GoesUpTo.of(List.of(new GoesUpTo.Position(VP_ENG, "VP Engineering"),
                new GoesUpTo.Position(PRIVATE_COUNCIL, "M&A council"), new GoesUpTo.Position(CEO, "CEO")), "Maya",
                Set.of(VP_ENG, CEO)::contains);

        assertThat(path.positions()).containsExactly("VP Engineering", GoesUpTo.HIDDEN, "CEO");
        assertThat(path.toString()).doesNotContain("M&A");
    }

    @Test
    void askedAtTheNodeItselfItGoesStraightToTheAsker() {
        assertThat(GoesUpTo.of(List.of(), "Priya", id -> true).positions()).isEmpty();
    }
}
