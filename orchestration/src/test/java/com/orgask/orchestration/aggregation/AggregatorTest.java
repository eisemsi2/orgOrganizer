package com.orgask.orchestration.aggregation;

import static org.assertj.core.api.Assertions.assertThat;

import com.orgask.core.SensitivityLabel;
import com.orgask.orchestration.ClaimDraft;
import com.orgask.orchestration.Gap;
import com.orgask.orchestration.Gap.Reason;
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
                .doesNotContain("Not covered");
        assertThat(result.gaps()).isEmpty();
        assertThat(result.claims()).singleElement().satisfies(c -> {
            assertThat(c.text()).isEqualTo("4 weeks");
            assertThat(c.label()).isEqualTo(SensitivityLabel.CONFIDENTIAL);
            assertThat(c.categories()).containsExactly("hr");
            assertThat(c.derivedFrom()).containsExactly(claim.id());
        });
    }

    @Test
    void theRulesCarryWhetherAClaimAnswersTheQuestion() {   // #29, review finding
        StoredClaim aside = new StoredClaim(UUID.randomUUID(), "QA runs on Fridays", SensitivityLabel.INTERNAL,
                List.of(), false);
        ChildResult qa = new ChildResult("QA lead", "answer", Optional.of("Fridays."), List.of(aside));

        assertThat(new Aggregator().aggregate(List.of(qa)).claims()).extracting(ClaimDraft::answersQuestion)
                .containsExactly(false);
    }

    // ------------------------------------------------------------------ ADR-0024: gaps are data, carried up

    @Test
    void missingChildrenMakeItPartialAndBecomeGapsNotText() {
        AggregatedAnswer result = aggregator.aggregate(List.of(
                answered("Backend", "About 4 weeks."),
                new ChildResult("Sales", "timed_out", Optional.empty(), List.of()),
                new ChildResult("Legal", "declined", Optional.of("not our area"), List.of()),
                new ChildResult("Billing", "failed", Optional.empty(), List.of())));

        assertThat(result.kind()).isEqualTo("partial");
        assertThat(result.text()).isEqualTo("Answers from 1 of 4 nodes:\n\n- Backend: About 4 weeks.");
        assertThat(result.gaps()).containsExactly(
                new Gap("Sales", Reason.TIMED_OUT, ""),
                new Gap("Legal", Reason.DECLINED, "not our area"),
                new Gap("Billing", Reason.FAILED, ""));
    }

    @Test
    void aChildsGapsComeFirstThenTheChildrenThatDidNotAnswer() {
        Gap accessibility = new Gap("Frontend lead", Reason.NOT_COVERED, "the accessibility review outcome");
        Gap loadTest = new Gap("Payments bot", Reason.TIMED_OUT, "");
        AggregatedAnswer result = aggregator.aggregate(List.of(
                new ChildResult("Legal", "declined", Optional.of("not our area"), List.of()),
                partial("Frontend lead", "QA passed.", accessibility),
                partial("Platform", "Mostly ready.", loadTest)));

        assertThat(result.kind()).isEqualTo("partial");
        assertThat(result.gaps()).containsExactly(accessibility, loadTest,
                new Gap("Legal", Reason.DECLINED, "not our area"));
    }

    @Test
    void aChildWhoseEveryStatementWasWithheldIsReportedOnceAsWithheld() {
        Gap withheld = new Gap("Backend bot", Reason.WITHHELD, "2 statements withheld by their reviewer");
        AggregatedAnswer result = aggregator.aggregate(List.of(
                new ChildResult("Backend bot", "declined", Optional.of("2 statements withheld by their reviewer."),
                        List.of(), List.of(withheld)),
                new ChildResult("Legal", "declined", Optional.of("not our area"), List.of(), List.of(
                        new Gap("Legal", Reason.WITHHELD, "elsewhere")))));

        assertThat(result.gaps()).containsExactly(withheld, new Gap("Legal", Reason.WITHHELD, "elsewhere"));
        assertThat(result.kind()).isEqualTo("declined");
    }

    @Test
    void aWithheldGapOfAnotherNodeDoesNotHideADecline() {
        Gap below = new Gap("Payments bot", Reason.WITHHELD, "1 statement withheld by their reviewer");
        AggregatedAnswer result = aggregator.aggregate(List.of(
                new ChildResult("Platform", "declined", Optional.of("nothing to add"), List.of(), List.of(below))));

        assertThat(result.gaps()).containsExactly(below, new Gap("Platform", Reason.DECLINED, "nothing to add"));
    }

    @Test
    void oneChildsGapMakesItPartialEvenWhenEveryChildAnswered() {
        Gap accessibility = new Gap("Frontend lead", Reason.NOT_COVERED, "the accessibility review outcome");
        AggregatedAnswer result = aggregator.aggregate(List.of(
                answered("Backend", "Ready."),
                partial("Frontend lead", "QA passed.", accessibility)));

        assertThat(result.kind()).isEqualTo("partial");
        assertThat(result.gaps()).containsExactly(accessibility);
    }

    @Test
    void nobodyAnsweredIsADeclineThatStillListsWhoAndWhatIsMissing() {
        Gap below = new Gap("Payments bot", Reason.TIMED_OUT, "");
        AggregatedAnswer result = aggregator.aggregate(List.of(
                new ChildResult("Sales", "timed_out", Optional.empty(), List.of()),
                new ChildResult("Platform", "declined", Optional.of("No answers."), List.of(), List.of(below))));

        assertThat(result.kind()).isEqualTo("declined");
        assertThat(result.text()).isEqualTo("No answers.");
        assertThat(result.claims()).isEmpty();
        assertThat(result.gaps()).as("Platform only passed the question on (#54)").containsExactly(below,
                new Gap("Sales", Reason.TIMED_OUT, ""));
    }

    @Test
    void aNodeThatOnlyPassedTheQuestionOnIsNeverReportedAsDeclining() {   // #54, two levels of passing on
        Gap withheld = new Gap("Status agent", Reason.WITHHELD, "1 statement withheld by their reviewer");
        AggregatedAnswer platform = aggregator.aggregate(List.of(new ChildResult("Status agent", "declined",
                Optional.of("1 statement withheld by their reviewer."), List.of(), List.of(withheld))));
        AggregatedAnswer engineering = aggregator.aggregate(List.of(passedOn("Platform", platform)));

        AggregatedAnswer top = aggregator.aggregate(List.of(passedOn("Engineering", engineering)));

        assertThat(top.kind()).isEqualTo("declined");
        assertThat(top.gaps()).containsExactly(withheld);
    }

    @Test
    void aReviewersWithholdAllIsStillReportedNextToTheGapsBelow() {   // ADR-0024 AC11: a decision, not a roll-up
        Gap below = new Gap("Payments bot", Reason.TIMED_OUT, "");
        AggregatedAnswer result = aggregator.aggregate(List.of(new ChildResult("Platform", "declined",
                Optional.of("Held for review; not released."), List.of(), List.of(below))));

        assertThat(result.gaps()).containsExactly(below,
                new Gap("Platform", Reason.DECLINED, "Held for review; not released."));
    }

    @Test
    void aPersonWhoDeclinesWithTheSameWordsIsReported() {   // no gaps from below: the node itself declined
        AggregatedAnswer result = aggregator.aggregate(List.of(
                new ChildResult("Legal", "declined", Optional.of("No answers."), List.of())));

        assertThat(result.gaps()).containsExactly(new Gap("Legal", Reason.DECLINED, "No answers."));
    }

    @Test
    void onlyADeclineKeepsItsReasonAsTheGapText() {
        // For a child without a response, answer holds whatever reason its task recorded, e.g. its routing reason:
        // that is why it declined, but says nothing about a timeout or a failure.
        AggregatedAnswer result = aggregator.aggregate(List.of(
                answered("Backend", "Ready."),
                new ChildResult("Sales", "timed_out", Optional.of("asks the node's holder"), List.of()),
                new ChildResult("Billing", "failed", Optional.of("asks the node's holder"), List.of())));

        assertThat(result.gaps()).containsExactly(new Gap("Sales", Reason.TIMED_OUT, ""),
                new Gap("Billing", Reason.FAILED, ""));
    }

    @Test
    void aLongDeclineReasonIsCutToTheGapLimit() {
        AggregatedAnswer result = aggregator.aggregate(List.of(
                answered("Backend", "Ready."),
                new ChildResult("Legal", "declined", Optional.of("r".repeat(1000)), List.of())));

        assertThat(result.gaps()).singleElement().satisfies(gap -> assertThat(gap.text()).hasSize(Gap.MAX_TEXT));
    }

    @Test
    void gapsOfIsWhatAggregateReports() {
        List<ChildResult> children = List.of(answered("Backend", "Ready."),
                new ChildResult("Sales", "timed_out", Optional.empty(), List.of()));

        assertThat(Aggregator.gapsOf(children)).isEqualTo(aggregator.aggregate(children).gaps());
    }

    @Test
    void multiLineAnswersStayInsideTheirBullet() {
        AggregatedAnswer result = aggregator.aggregate(List.of(answered("Backend", "line one\nline two")));
        assertThat(result.text()).contains("- Backend: line one\n  line two");
    }

    /** A node whose own answer is the roll-up of its reports. */
    @Test
    void aPartAnotherChildWasAskedAboutIsNotReportedAsAskedOfNobody() {   // ADR-0024 AC18, #48
        String both = "Is checkout ready? Also, who orders the laptops?";
        Gap laptops = new Gap("VP Engineering", Reason.NOT_ASKED, "who orders the laptops?");
        Gap checkout = new Gap("VP Operations", Reason.NOT_ASKED, "Is checkout ready?");

        assertThat(gapsOf(partial("VP Engineering", "Ready.", laptops).asked(both),
                partial("VP Operations", "Olga does.", checkout).asked(both))).as("each covers the other").isEmpty();
        assertThat(gapsOf(partial("VP Engineering", "Ready.", laptops).asked(both),
                answered("VP Sales", "Sold.").asked("What did we sell?"))).as("nobody else was asked").containsExactly(laptops);
    }

    @Test
    void aPartEveryChildLeftOutIsReportedOnce() {
        String both = "Is checkout ready? Also, who orders the laptops?";
        Gap first = new Gap("VP Engineering", Reason.NOT_ASKED, "who orders the laptops?");
        Gap second = new Gap("VP Operations", Reason.NOT_ASKED, "who orders the laptops");
        Gap unnamed = new Gap("VP Operations", Reason.NOT_ASKED, "");

        assertThat(gapsOf(partial("VP Engineering", "Ready.", first).asked(both),
                partial("VP Operations", "Ready.", second).asked(both))).containsExactly(first);
        assertThat(gapsOf(partial("VP Engineering", "Ready.", first).asked(both),
                partial("VP Operations", "Ready.", unnamed).asked(both)))
                .as("a part without text may be the same one, so nothing is dropped").containsExactly(first, unnamed);
    }

    @Test
    void aPartWhoseOtherReportGaveNoAnswerIsThatReportsGap() {
        String both = "Is checkout ready? Also, who orders the laptops?";
        Gap laptops = new Gap("VP Engineering", Reason.NOT_ASKED, "who orders the laptops?");

        assertThat(gapsOf(partial("VP Engineering", "Ready.", laptops).asked(both),
                new ChildResult("VP Operations", "timed_out", Optional.empty(), List.of()).asked(both)))
                .containsExactly(new Gap("VP Operations", Reason.TIMED_OUT, ""));
    }

    private static List<Gap> gapsOf(ChildResult... children) {
        return Aggregator.gapsOf(List.of(children));
    }

    private static ChildResult passedOn(String title, AggregatedAnswer rolledUp) {
        return new ChildResult(title, rolledUp.kind(), Optional.of(rolledUp.text()), List.of(), rolledUp.gaps());
    }

    private static ChildResult partial(String title, String answer, Gap... gaps) {
        return new ChildResult(title, "partial", Optional.of(answer), List.of(), List.of(gaps));
    }

    private static ChildResult answered(String title, String answer, StoredClaim... claims) {
        return new ChildResult(title, "answer", Optional.of(answer), List.of(claims));
    }

    private static StoredClaim claim(String text, SensitivityLabel label, List<String> categories) {
        return new StoredClaim(UUID.randomUUID(), text, label, categories);
    }

}
