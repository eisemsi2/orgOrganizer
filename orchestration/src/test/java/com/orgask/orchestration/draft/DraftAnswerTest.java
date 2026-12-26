package com.orgask.orchestration.draft;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.orgask.core.SensitivityLabel;
import com.orgask.orchestration.ClaimDraft;
import com.orgask.orchestration.StoredClaim;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** What goes up from a hybrid node when it isn't the draft itself (ADR-0023 §2 and §3). */
class DraftAnswerTest {

    private static final UUID CAROL = UUID.fromString("00000000-0000-7000-8000-0000000000a4");
    private static final UUID PASSED = UUID.fromString("00000000-0000-7000-8000-0000000000d1");
    private static final UUID SALARY = UUID.fromString("00000000-0000-7000-8000-0000000000d2");
    private static final UUID ON_CALL = UUID.fromString("00000000-0000-7000-8000-0000000000d3");

    /** The agent's draft at the backend lead: one internal claim, one confidential with categories, one internal. */
    private static final Draft DRAFT = new Draft("Backend lead", "The API passed load testing on 9 Dec. ...", List.of(
            new StoredClaim(PASSED, "The payment API passed load testing on 9 Dec.", SensitivityLabel.INTERNAL,
                    List.of()),
            new StoredClaim(SALARY, "The contractor running the tests costs 900 a day.", SensitivityLabel.CONFIDENTIAL,
                    List.of("financial", "compensation")),
            new StoredClaim(ON_CALL, "Alice is on call this week.", SensitivityLabel.INTERNAL, List.of("pii"))));

    // ------------------------------------------------------------------ written (AC3, AC5)

    @Test
    void aWrittenAnswerIsOneClaimInThePersonsWords() {
        DraftAnswer answer = DraftAnswer.written(DRAFT, "  It passed, but we retest on Thursday.\n", CAROL);

        assertThat(answer.text()).isEqualTo("It passed, but we retest on Thursday.");
        assertThat(answer.claims()).singleElement()
                .extracting(ClaimDraft::text).isEqualTo("It passed, but we retest on Thursday.");
    }

    @Test
    void aWrittenAnswerIsAsSensitiveAsTheStrictestDraftClaim() {
        ClaimDraft claim = DraftAnswer.written(DRAFT, "It passed.", CAROL).claims().getFirst();

        // The person saw the confidential claim, so whatever they wrote may contain it.
        assertThat(claim.label()).isEqualTo(SensitivityLabel.CONFIDENTIAL);
    }

    @Test
    void aWrittenAnswerKeepsEveryDraftCategoryOnceInTheCanonicalOrder() {
        ClaimDraft claim = DraftAnswer.written(DRAFT, "It passed.", CAROL).claims().getFirst();

        // ClaimDraft.CATEGORIES order: pii, hr, compensation, health, financial, legal.
        assertThat(claim.categories()).containsExactly("pii", "compensation", "financial");
    }

    @Test
    void aWrittenAnswerDerivesFromEveryDraftClaimInOrder() {
        ClaimDraft claim = DraftAnswer.written(DRAFT, "It passed.", CAROL).claims().getFirst();

        assertThat(claim.derivedFrom()).containsExactly(PASSED, SALARY, ON_CALL);
    }

    @Test
    void aWrittenAnswerNamesThePersonAndTheNode() {
        ClaimDraft claim = DraftAnswer.written(DRAFT, "It passed.", CAROL).claims().getFirst();

        assertThat(claim.sources()).containsExactly(
                Map.of("type", "human", "userId", CAROL.toString()),
                Map.of("type", "node", "title", "Backend lead"));
    }

    @Test
    void aBlankWrittenAnswerIsRefused() {
        assertThatThrownBy(() -> DraftAnswer.written(DRAFT, " \n ", CAROL))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void anAnswerWrittenFromAnEmptyDraftIsRefused() {
        // A draft always has claims (the agent activity stores at least one); with none, nothing could carry its
        // labels, so this is a bug in the caller, not something to paper over with a default label.
        assertThatThrownBy(() -> DraftAnswer.written(new Draft("Backend lead", "x", List.of()), "It passed.", CAROL))
                .isInstanceOf(IllegalArgumentException.class);
    }

    // ------------------------------------------------------------------ released (AC8)

    @Test
    void aReleasedDraftCarriesEveryClaimUnchangedAndDerivesEachFromItsOriginal() {
        List<ClaimDraft> claims = DraftAnswer.released(DRAFT).claims();

        assertThat(claims).hasSize(4);
        for (int i = 0; i < 3; i++) {
            StoredClaim original = DRAFT.claims().get(i);
            assertThat(claims.get(i).text()).isEqualTo(original.text());
            assertThat(claims.get(i).label()).isEqualTo(original.label());
            assertThat(claims.get(i).categories()).isEqualTo(original.categories());
            assertThat(claims.get(i).derivedFrom()).containsExactly(original.id());
            assertThat(claims.get(i).sources()).containsExactly(Map.of("type", "node", "title", "Backend lead"));
        }
    }

    @Test
    void aReleasedDraftEndsWithANoteThatItWasNotReviewed() {
        DraftAnswer released = DraftAnswer.released(DRAFT);
        String note = "Not reviewed: drafted by the agent at Backend lead; nobody approved it before the deadline.";

        assertThat(released.text()).isEqualTo(DRAFT.text() + "\n\n" + note);
        ClaimDraft last = released.claims().getLast();
        assertThat(last.text()).isEqualTo(note);
        // The note quotes no claim, so it is internal whatever the draft holds, and derives from nothing.
        assertThat(last.label()).isEqualTo(SensitivityLabel.INTERNAL);
        assertThat(last.categories()).isEmpty();
        assertThat(last.derivedFrom()).isEmpty();
        assertThat(last.sources()).containsExactly(Map.of("type", "node", "title", "Backend lead"));
    }

    @Test
    void anEmptyDraftIsNeverReleased() {
        assertThatThrownBy(() -> DraftAnswer.released(new Draft("Backend lead", "x", List.of())))
                .isInstanceOf(IllegalArgumentException.class);
    }

    // ------------------------------------------------------------------ tool data (ADR-0025 §4)

    @Test
    void aReleasedDraftLeavesItsToolClaimsBehindAndRebuildsItsText() {
        DraftAnswer released = DraftAnswer.released(DRAFT, Set.of(1));

        assertThat(released.claims()).extracting(ClaimDraft::text).containsExactly(
                DRAFT.claims().get(0).text(), DRAFT.claims().get(2).text(),
                "Not reviewed: drafted by the agent at Backend lead; nobody approved it before the deadline.");
        assertThat(released.claims().get(0).derivedFrom()).containsExactly(PASSED);
        assertThat(released.text()).isEqualTo("- " + DRAFT.claims().get(0).text() + " (Backend lead)\n- "
                + DRAFT.claims().get(2).text() + " (Backend lead)\n\n"
                + "Not reviewed: drafted by the agent at Backend lead; nobody approved it before the deadline.")
                .as("the agent's own text may repeat what was left behind").doesNotContain(DRAFT.text());
    }

    @Test
    void aDraftWithoutToolClaimsIsReleasedAsBefore() {
        assertThat(DraftAnswer.released(DRAFT, Set.of())).isEqualTo(DraftAnswer.released(DRAFT));
    }

    @Test
    void aDraftOfOnlyToolClaimsReleasesNothing() {
        assertThat(DraftAnswer.released(DRAFT, Set.of(0, 1, 2)).claims()).isEmpty();
        assertThatThrownBy(() -> DraftAnswer.released(DRAFT, Set.of(3))).isInstanceOf(IllegalArgumentException.class);
    }
}
