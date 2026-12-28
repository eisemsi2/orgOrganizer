package com.orgask.orchestration.hold;

import static com.orgask.orchestration.hold.HoldFixtures.BACKEND;
import static com.orgask.orchestration.hold.HoldFixtures.FRONTEND;
import static com.orgask.orchestration.hold.HoldFixtures.QA;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.orgask.core.SensitivityLabel;
import com.orgask.orchestration.ClaimDraft;
import com.orgask.orchestration.Gap;
import com.orgask.orchestration.Gap.Reason;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** What goes up when a hold ends (ADR-0022 §3 and §5). */
class FinalAnswerTest {

    private static final UUID PRIYA = UUID.fromString("00000000-0000-7000-8000-0000000000aa");

    /** A child that declined: the draft is then partial (ADR-0024). */
    private static final Gap SRE = new Gap("sre", Reason.DECLINED, "");

    /**
     * The fixture's answer as the aggregator stores it, with sources naming the child nodes. Claims 0, 1 and 3 are
     * held; QA's claim is confidential HR.
     */
    private static HeldDraft draft(List<Gap> gaps) {
        List<ClaimDraft> claims = List.of(
                new ClaimDraft("The launch is on track.", SensitivityLabel.INTERNAL, List.of(), nodes("frontend_lead"),
                        List.of(FRONTEND)),
                new ClaimDraft("Two blockers are open.", SensitivityLabel.CONFIDENTIAL, List.of("hr"), nodes("qa_lead"),
                        List.of(QA)),
                new ClaimDraft("Alice is on call this week.", SensitivityLabel.INTERNAL, List.of(), nodes("backend_bot"),
                        List.of(BACKEND)),
                new ClaimDraft("Frontend says on track; QA says two blockers are open.", SensitivityLabel.CONFIDENTIAL,
                        List.of("hr"), nodes("frontend_lead", "qa_lead"), List.of(FRONTEND, QA)));
        return new HeldDraft(gaps.isEmpty() ? "answer" : "partial", "(the aggregated text)", claims, Set.of(0, 1, 3),
                "vp_eng", gaps);
    }

    private static List<Map<String, String>> nodes(String... titles) {
        return List.of(titles).stream().map(title -> Map.of("type", "node", "title", title)).toList();
    }

    // ------------------------------------------------------------------ the reviewer writes the answer

    @Test
    void theReviewersStatementReplacesTheHeldClaimsAndTheOthersStay() {
        FinalAnswer answer = FinalAnswer.rewrite(draft(List.of()), "Two blockers; launch slips a week.", PRIYA);

        assertThat(answer.kind()).isEqualTo("answer");
        assertThat(answer.claims()).extracting(ClaimDraft::text)
                .containsExactly("Alice is on call this week.", "Two blockers; launch slips a week.");
        assertThat(answer.text()).isEqualTo("""
                - Alice is on call this week. (backend_bot)
                - Two blockers; launch slips a week. (reviewed at vp_eng)""");
    }

    @Test
    void aClaimThatWasAsideStaysUnderAlsoSaidAfterAReview() {   // #29, review finding
        HeldDraft full = draft(List.of());
        List<ClaimDraft> claims = new java.util.ArrayList<>(full.claims());
        ClaimDraft alice = claims.get(2);
        claims.set(2, new ClaimDraft(alice.text(), alice.label(), alice.categories(), alice.sources(),
                alice.derivedFrom(), false));
        HeldDraft withAside = new HeldDraft(full.kind(), full.text(), claims, full.heldClaims(), full.nodeTitle(),
                full.gaps());

        assertThat(FinalAnswer.rewrite(withAside, "Two blockers; launch slips a week.", PRIYA).text()).isEqualTo("""
                - Two blockers; launch slips a week. (reviewed at vp_eng)

                Also said (1):
                - Alice is on call this week. (backend_bot)""");
        // With every answering claim withheld, only the aside is left: listed plainly, as the aggregator does.
        assertThat(FinalAnswer.release(withAside, TimeoutAction.WITHHOLD_HELD).text())
                .startsWith("- Alice is on call this week.").doesNotContain("Also said");
    }

    @Test
    void aStatementReplacingOnlyAsideClaimsIsAsideToo() {   // #29, review finding
        HeldDraft full = draft(List.of());
        List<ClaimDraft> claims = full.claims().stream().map(claim -> new ClaimDraft(claim.text(), claim.label(),
                claim.categories(), claim.sources(), claim.derivedFrom(), false)).toList();
        HeldDraft allAside = new HeldDraft(full.kind(), full.text(), claims, full.heldClaims(), full.nodeTitle(),
                full.gaps());

        assertThat(FinalAnswer.rewrite(allAside, "Settled.", PRIYA).claims().getLast().answersQuestion()).isFalse();
        assertThat(FinalAnswer.rewrite(draft(List.of()), "Settled.", PRIYA).claims().getLast().answersQuestion())
                .as("it replaces claims that answered").isTrue();
    }

    @Test
    void theReviewersStatementIsNeverLessSensitiveThanWhatItReplaces() {
        ClaimDraft reviewed = FinalAnswer.rewrite(draft(List.of()), "Two blockers; launch slips a week.", PRIYA)
                .claims().getLast();

        // It derives from every child claim the held claims cite, so the database checks it against them too.
        assertThat(reviewed.derivedFrom()).containsExactly(FRONTEND, QA);
        assertThat(reviewed.label()).isEqualTo(SensitivityLabel.CONFIDENTIAL);
        assertThat(reviewed.categories()).containsExactly("hr");
        assertThat(reviewed.sources()).containsExactly(Map.of("type", "human", "userId", PRIYA.toString()),
                Map.of("type", "node", "title", "vp_eng"));
    }

    @Test
    void aKeptClaimGoesUpAsItWasWithItsProvenance() {
        ClaimDraft kept = FinalAnswer.rewrite(draft(List.of()), "Settled.", PRIYA).claims().getFirst();

        assertThat(kept).isEqualTo(draft(List.of()).claims().get(2));
    }

    @Test
    void gapsStayGapsAndOutOfTheText() {
        FinalAnswer answer = FinalAnswer.rewrite(draft(List.of(SRE)), "Settled.", PRIYA);

        assertThat(answer.kind()).isEqualTo("partial");
        assertThat(answer.gaps()).containsExactly(SRE);
        assertThat(answer.text()).endsWith("- Settled. (reviewed at vp_eng)");
    }

    @Test
    void everyEndingButWithholdAllKeepsTheGaps() {
        assertThat(FinalAnswer.approve(draft(List.of(SRE)), QA_UNSEEN).gaps()).containsExactly(SRE);
        assertThat(FinalAnswer.rewrite(draft(List.of(SRE)), "Settled.", PRIYA, QA_UNSEEN).gaps()).containsExactly(SRE);
        for (TimeoutAction action : List.of(TimeoutAction.RELEASE_MARKED, TimeoutAction.WITHHOLD_HELD)) {
            FinalAnswer answer = FinalAnswer.release(draft(List.of(SRE)), action);
            assertThat(answer.gaps()).as(action.name()).containsExactly(SRE);
            assertThat(answer.text()).as(action.name()).doesNotContain("sre");
        }
        assertThat(FinalAnswer.release(draft(List.of(SRE)), TimeoutAction.WITHHOLD_ALL).gaps()).isEmpty();
    }

    @Test
    void thereIsNothingToRewriteWhenNothingIsHeld() {
        HeldDraft nothingHeld = new HeldDraft("answer", "t", draft(List.of()).claims(), Set.of(), "vp_eng",
                List.of());

        assertThatThrownBy(() -> FinalAnswer.rewrite(nothingHeld, "Settled.", PRIYA))
                .isInstanceOf(IllegalArgumentException.class);
    }

    // ------------------------------------------------------------------ claims the reviewer can't see (AC10)

    /** The reviewer can't view QA's answer: claim 1 cites only QA, the conflict (3) cites QA too. */
    private static final Set<Integer> QA_UNSEEN = Set.of(1, 3);

    private static final String UNSEEN_NOTE =
            "2 statements went up unreviewed: the reviewer at vp_eng can't see where they come from.";

    @Test
    void theReviewersStatementReplacesOnlyTheHeldClaimsTheyCanSee() {
        FinalAnswer answer = FinalAnswer.rewrite(draft(List.of()), "Frontend is late.", PRIYA, QA_UNSEEN);

        // The claims they can't see go up as they were, in place, followed by the statement and a note.
        assertThat(answer.claims()).extracting(ClaimDraft::text).containsExactly("Two blockers are open.",
                "Alice is on call this week.", "Frontend says on track; QA says two blockers are open.",
                "Frontend is late.", UNSEEN_NOTE);
        assertThat(answer.text()).isEqualTo("""
                - Two blockers are open. (qa_lead)
                - Alice is on call this week. (backend_bot)
                - Frontend says on track; QA says two blockers are open. (frontend_lead; qa_lead)
                - Frontend is late. (reviewed at vp_eng)

                %s""".formatted(UNSEEN_NOTE));
    }

    @Test
    void theReviewersStatementDerivesOnlyFromWhatTheyCouldSee() {
        ClaimDraft reviewed = FinalAnswer.rewrite(draft(List.of()), "Frontend is late.", PRIYA, QA_UNSEEN)
                .claims().get(3);

        assertThat(reviewed.derivedFrom()).containsExactly(FRONTEND);
        assertThat(reviewed.label()).isEqualTo(SensitivityLabel.INTERNAL);
        assertThat(reviewed.categories()).isEmpty();
    }

    @Test
    void aReviewerWhoCanSeeNoneOfTheHeldClaimsCantRewriteThem() {
        assertThatThrownBy(() -> FinalAnswer.rewrite(draft(List.of()), "Settled.", PRIYA, Set.of(0, 1, 3)))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void approvingWhatTheReviewerCouldSeeSendsEverythingUpAndSaysWhatWasNotReviewed() {
        FinalAnswer answer = FinalAnswer.approve(draft(List.of()), QA_UNSEEN);

        assertThat(answer.kind()).isEqualTo("answer");
        assertThat(answer.text()).isEqualTo("(the aggregated text)\n\n" + UNSEEN_NOTE);
        assertThat(answer.claims().subList(0, 4)).isEqualTo(draft(List.of()).claims());
        assertThat(answer.claims().getLast()).satisfies(note -> {
            assertThat(note.text()).isEqualTo(UNSEEN_NOTE);
            assertThat(note.derivedFrom()).isEmpty();
            assertThat(note.sources()).containsExactly(Map.of("type", "node", "title", "vp_eng"));
        });
    }

    @Test
    void approvalWithNothingUnseenSendsTheDraftItselfSoThereIsNoNewVersion() {
        assertThatThrownBy(() -> FinalAnswer.approve(draft(List.of()), Set.of()))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void onlyHeldClaimsCanBeUnseen() {
        assertThatThrownBy(() -> FinalAnswer.rewrite(draft(List.of()), "Settled.", PRIYA, Set.of(2)))
                .isInstanceOf(IllegalArgumentException.class);
    }

    // ------------------------------------------------------------------ nobody decided

    @Test
    void releaseMarkedSendsTheAnswerUnchangedWithANote() {
        FinalAnswer answer = FinalAnswer.release(draft(List.of()), TimeoutAction.RELEASE_MARKED);

        String note = "Not reviewed: vp_eng held this answer for review, but nobody decided before the deadline.";
        assertThat(answer.kind()).isEqualTo("answer");
        assertThat(answer.text()).isEqualTo("(the aggregated text)\n\n" + note);
        // The note is a claim too, so it survives the next aggregation up, which works on claims.
        assertThat(answer.claims()).hasSize(5).last().satisfies(claim -> {
            assertThat(claim.text()).isEqualTo(note);
            assertThat(claim.derivedFrom()).isEmpty();
            assertThat(claim.sources()).containsExactly(Map.of("type", "node", "title", "vp_eng"));
        });
        assertThat(answer.claims().subList(0, 4)).isEqualTo(draft(List.of()).claims());
    }

    @Test
    void withholdHeldSendsOnlyWhatWasNotHeldAndSaysHowMuchIsMissing() {
        FinalAnswer answer = FinalAnswer.release(draft(List.of(SRE)),
                TimeoutAction.WITHHOLD_HELD);

        assertThat(answer.kind()).isEqualTo("partial");
        assertThat(answer.claims()).extracting(ClaimDraft::text).containsExactly("Alice is on call this week.",
                "3 statements withheld pending review at vp_eng.");
        assertThat(answer.text()).isEqualTo("""
                - Alice is on call this week. (backend_bot)

                3 statements withheld pending review at vp_eng.""");
        assertThat(answer.gaps()).containsExactly(SRE);
    }

    @Test
    void withholdAllSendsNothingButTheNoteAndTheNodeBecomesAGap() {
        FinalAnswer answer = FinalAnswer.release(draft(List.of()), TimeoutAction.WITHHOLD_ALL);

        assertThat(answer.kind()).isEqualTo("declined");
        assertThat(answer.text()).isEqualTo("Held for review at vp_eng, not released.");
        assertThat(answer.claims()).isEmpty();
    }

    @Test
    void notesNeverQuoteAHeldClaim() {
        for (TimeoutAction action : TimeoutAction.values()) {
            FinalAnswer answer = FinalAnswer.release(draft(List.of()), action);
            String notes = answer.claims().stream().filter(claim -> claim.derivedFrom().isEmpty())
                    .map(ClaimDraft::text).reduce("", String::concat);
            assertThat(notes).as(action.name()).doesNotContain("blockers").doesNotContain("on track");
        }
    }
}
