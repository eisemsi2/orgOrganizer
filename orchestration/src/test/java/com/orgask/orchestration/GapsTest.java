package com.orgask.orchestration;

import static org.assertj.core.api.Assertions.assertThat;

import com.orgask.orchestration.Gap.Reason;
import java.util.List;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

/** ADR-0024 §4, AC7: one renderer writes the "Not covered:" section, showing at most ten gaps. */
class GapsTest {

    @Test
    void noGapsIsNoSection() {
        assertThat(Gaps.render(List.of())).isEmpty();
    }

    @Test
    void eachReasonReadsAsASentence() {
        assertThat(Gaps.render(List.of(
                new Gap("Frontend lead", Reason.NOT_COVERED, "the outcome of the accessibility review"),
                new Gap("Legal", Reason.DECLINED, "not our area"),
                new Gap("Security", Reason.DECLINED, ""),
                new Gap("Sales", Reason.TIMED_OUT, ""),
                new Gap("Billing", Reason.FAILED, ""),
                new Gap("Backend bot", Reason.WITHHELD, "2 statements withheld by their reviewer"),
                new Gap("CEO", Reason.NOT_ASKED, "who orders the laptops?"),
                new Gap("CEO", Reason.NOT_ASKED, "")))).contains("""
                Not covered:
                - Frontend lead: the outcome of the accessibility review
                - Legal declined: not our area
                - Security declined
                - Sales: no answer before the deadline
                - Billing: failed
                - Backend bot: 2 statements withheld by their reviewer
                - Nobody was asked about: who orders the laptops?
                - Nobody was asked about one part of the question""");
    }

    @Test
    void moreThanTenGapsShowsTenAndCountsTheRest() {
        List<Gap> thirteen = IntStream.rangeClosed(1, 13)
                .mapToObj(i -> new Gap("Team " + i, Reason.NOT_COVERED, "part " + i)).toList();

        String section = Gaps.render(thirteen).orElseThrow();

        assertThat(section.lines()).hasSize(1 + Gaps.MAX_SHOWN + 1);
        assertThat(section).contains("- Team 10: part 10").doesNotContain("Team 11").endsWith("\n- and 3 more");
    }

    @Test
    void exactlyTenGapsHasNoCount() {
        List<Gap> ten = IntStream.rangeClosed(1, 10)
                .mapToObj(i -> new Gap("Team " + i, Reason.TIMED_OUT, "")).toList();

        assertThat(Gaps.render(ten).orElseThrow()).endsWith("- Team 10: no answer before the deadline");
    }
}
