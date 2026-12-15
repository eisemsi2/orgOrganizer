package com.orgask.orchestration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.orgask.orchestration.Gap.Reason;
import org.junit.jupiter.api.Test;

/** ADR-0024 §1–2: a gap's text is short, one line, and never longer than the database allows. */
class GapTest {

    @Test
    void ofStripsTheTextAndJoinsItsLines() {
        Gap gap = Gap.of("Frontend lead", Reason.NOT_COVERED, "  the outcome of\n   the accessibility review \n");

        assertThat(gap).isEqualTo(new Gap("Frontend lead", Reason.NOT_COVERED, "the outcome of the accessibility review"));
    }

    @Test
    void ofCutsLongTextToTheLimitEndingInAnEllipsis() {
        Gap gap = Gap.of("Legal", Reason.DECLINED, "x".repeat(Gap.MAX_TEXT + 50));

        assertThat(gap.text()).hasSize(Gap.MAX_TEXT).endsWith("…").startsWith("x".repeat(Gap.MAX_TEXT - 1));
    }

    @Test
    void ofKeepsTextThatIsExactlyAtTheLimit() {
        String text = "y".repeat(Gap.MAX_TEXT);

        assertThat(Gap.of("Legal", Reason.DECLINED, text).text()).isEqualTo(text);
    }

    @Test
    void aGapMayHaveNoText() {
        assertThat(Gap.of("Sales", Reason.TIMED_OUT, "").text()).isEmpty();
    }

    @Test
    void aGapNeedsANodeAndTextWithinTheLimit() {
        assertThatThrownBy(() -> new Gap(" ", Reason.FAILED, "")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new Gap("Legal", Reason.DECLINED, "z".repeat(Gap.MAX_TEXT + 1)))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void reasonsAreStoredInLowerCase() {
        assertThat(Reason.NOT_COVERED.dbValue()).isEqualTo("not_covered");
        assertThat(Reason.TIMED_OUT.dbValue()).isEqualTo("timed_out");
    }
}
