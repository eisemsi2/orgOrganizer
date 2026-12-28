package com.orgask.orchestration.hold;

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

/** ADR-0025 §4: what goes up when the holder decides on tool-based claims, claim by claim, or doesn't decide. */
class ToolDataReviewTest {

    private static final UUID ZOE = UUID.fromString("00000000-0000-7000-8000-0000000000ee");
    private static final UUID CHARTER_CLAIM = UUID.fromString("00000000-0000-7000-8000-000000000c01");
    private static final UUID ISSUE_CLAIM = UUID.fromString("00000000-0000-7000-8000-000000000c02");
    private static final UUID LOAD_CLAIM = UUID.fromString("00000000-0000-7000-8000-000000000c03");
    private static final List<UUID> IDS = List.of(CHARTER_CLAIM, ISSUE_CLAIM, LOAD_CLAIM);

    private static final Map<String, String> AGENT = Map.of("type", "agent", "nodeId", "n1", "model", "muse-spark-1.3");
    private static final Map<String, String> GITHUB_1 = Map.of("type", "tool", "toolCallId", "t1", "server", "GitHub");
    private static final Map<String, String> GITHUB_2 = Map.of("type", "tool", "toolCallId", "t2", "server", "GitHub");

    /** The agent's answer: one charter claim, two claims citing GitHub (indexes 1 and 2, held). */
    private static HeldDraft draft(List<Gap> gaps) {
        return new HeldDraft(gaps.isEmpty() ? "answer" : "partial",
                "Alice is on call. Issue #42 in acme/payments-api: card numbers logged.", List.of(
                        new ClaimDraft("Alice is on call this week.", SensitivityLabel.INTERNAL, List.of(), List.of(AGENT),
                                List.of()),
                        new ClaimDraft("Issue #42 in acme/payments-api: card numbers are logged.",
                                SensitivityLabel.CONFIDENTIAL, List.of("financial"), List.of(AGENT, GITHUB_1), List.of()),
                        new ClaimDraft("The payment API passed load testing.", SensitivityLabel.CONFIDENTIAL, List.of(),
                                List.of(AGENT, GITHUB_2), List.of())),
                Set.of(1, 2), "Backend bot", gaps);
    }

    // ------------------------------------------------------------------ approve, rewrite, withhold

    @Test
    void approvedClaimsGoUpAsWrittenCitingTheServerAndTheReviewerIsRecorded() {
        FinalAnswer answer = FinalAnswer.perClaim(draft(List.of()), IDS,
                Map.of(1, ClaimChoice.approve(), 2, ClaimChoice.approve()), ZOE);

        assertThat(answer.kind()).isEqualTo("answer");
        assertThat(answer.gaps()).isEmpty();
        assertThat(answer.claims()).extracting(ClaimDraft::text).containsExactly("Alice is on call this week.",
                "Issue #42 in acme/payments-api: card numbers are logged.", "The payment API passed load testing.");
        assertThat(answer.claims().get(1).sources()).contains(GITHUB_1, Map.of("type", "human", "userId", ZOE.toString()));
        assertThat(answer.claims().get(0).sources()).as("charter claims weren't reviewed").containsExactly(AGENT);
        assertThat(answer.text()).isEqualTo("""
                - Alice is on call this week. (Backend bot)
                - Issue #42 in acme/payments-api: card numbers are logged. (Backend bot, via GitHub)
                - The payment API passed load testing. (Backend bot, via GitHub)""");
    }

    @Test
    void aRewriteReplacesTheClaimKeepsItsLabelAndCategoriesAndDerivesFromIt() {
        FinalAnswer answer = FinalAnswer.perClaim(draft(List.of()), IDS,
                Map.of(1, ClaimChoice.rewrite("Not ready: one security fix is open."), 2, ClaimChoice.approve()), ZOE);

        ClaimDraft rewritten = answer.claims().get(1);
        assertThat(rewritten.text()).isEqualTo("Not ready: one security fix is open.");
        assertThat(rewritten.label()).isEqualTo(SensitivityLabel.CONFIDENTIAL);
        assertThat(rewritten.categories()).containsExactly("financial");
        assertThat(rewritten.derivedFrom()).containsExactly(ISSUE_CLAIM);
        assertThat(rewritten.sources()).contains(Map.of("type", "human", "userId", ZOE.toString()));
        assertThat(answer.text()).contains("- Not ready: one security fix is open. (Backend bot, via GitHub)")
                .doesNotContain("#42").doesNotContain("payments-api");
    }

    @Test
    void withheldAndUndecidedClaimsDontGoUpAndAreCountedInAWithheldGap() {
        FinalAnswer answer = FinalAnswer.perClaim(draft(List.of()), IDS, Map.of(1, ClaimChoice.withhold()), ZOE);

        assertThat(answer.claims()).extracting(ClaimDraft::text).containsExactly("Alice is on call this week.");
        assertThat(answer.kind()).isEqualTo("partial");
        assertThat(answer.gaps()).containsExactly(
                new Gap("Backend bot", Reason.WITHHELD, "2 statements withheld by their reviewer"));
        assertThat(answer.text()).isEqualTo("- Alice is on call this week. (Backend bot)");
    }

    @Test
    void theAgentsOwnTextNeverGoesUpOnceAnythingWasHeld() {
        FinalAnswer answer = FinalAnswer.perClaim(draft(List.of()), IDS,
                Map.of(1, ClaimChoice.withhold(), 2, ClaimChoice.approve()), ZOE);

        assertThat(answer.text()).doesNotContain("acme/payments-api").doesNotContain("card numbers");
        assertThat(answer.gaps()).containsExactly(
                new Gap("Backend bot", Reason.WITHHELD, "1 statement withheld by their reviewer"));
    }

    @Test
    void whenNothingIsLeftTheNodeGoesUpAsAWithheldGapOnly() {
        HeldDraft onlyTools = new HeldDraft("answer", "Issue #42 is open.", List.of(draft(List.of()).claims().get(1)),
                Set.of(0), "Backend bot", List.of());

        FinalAnswer answer = FinalAnswer.unreviewed(onlyTools, List.of(ISSUE_CLAIM), FinalAnswer.Unreviewed.NO_REVIEWER);

        assertThat(answer.kind()).isEqualTo("declined");
        assertThat(answer.claims()).isEmpty();
        assertThat(answer.text()).as("nobody could review it (#16)").isEqualTo("1 statement withheld: nobody could review them.");
        assertThat(answer.gaps()).containsExactly(
                new Gap("Backend bot", Reason.WITHHELD, "1 statement withheld: nobody could review them"));
    }

    @Test
    void noDecisionAtTheDeadlineWithholdsEveryHeldClaimAndKeepsTheAnswersGaps() {
        Gap notCovered = new Gap("Backend bot", Reason.NOT_COVERED, "the accessibility review");

        FinalAnswer answer = FinalAnswer.unreviewed(draft(List.of(notCovered)), IDS, FinalAnswer.Unreviewed.DEADLINE);

        assertThat(answer.claims()).extracting(ClaimDraft::text).containsExactly("Alice is on call this week.");
        assertThat(answer.gaps()).as("nobody decided: not 'by their reviewer' (#16)").containsExactly(notCovered,
                new Gap("Backend bot", Reason.WITHHELD, "2 statements not reviewed before the deadline, so withheld"));
        assertThat(answer.kind()).isEqualTo("partial");
    }

    @Test
    void aChoiceForAClaimThatIsntHeldIsRefused() {
        assertThatThrownBy(() -> FinalAnswer.perClaim(draft(List.of()), IDS, Map.of(0, ClaimChoice.approve()), ZOE))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> FinalAnswer.perClaim(draft(List.of()), List.of(CHARTER_CLAIM), Map.of(), ZOE))
                .as("one id per claim").isInstanceOf(IllegalArgumentException.class);
    }

    // ------------------------------------------------------------------ choices and decisions

    @Test
    void aRewriteNeedsTextAndTheOtherActionsTakeNone() {
        assertThatThrownBy(() -> ClaimChoice.rewrite(" ")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> ClaimChoice.rewrite("x".repeat(HoldDecision.Rewrite.MAX_TEXT + 1)))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new ClaimChoice(ClaimChoice.Action.APPROVE, "text"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(ClaimChoice.rewrite("  Not ready.  ").text()).isEqualTo("Not ready.");
    }

    @Test
    void aPerClaimDecisionIsAHoldDecisionTheMachineAccepts() {
        HoldDecision decision = new HoldDecision.PerClaim(ZOE, Map.of(ISSUE_CLAIM, ClaimChoice.approve()));
        HoldMachine machine = new HoldMachine(TimeoutAction.WITHHOLD_HELD);

        assertThat(machine.next(HoldState.AWAITING_REVIEW, new HoldEvent.Decided(decision)).effects())
                .containsExactly(new HoldEffect.RecordDecision(decision));
        assertThatThrownBy(() -> new HoldDecision.PerClaim(ZOE, Map.of())).isInstanceOf(IllegalArgumentException.class);
    }
}
