package com.orgask.orchestration.notify;

import static org.assertj.core.api.Assertions.assertThat;

import com.orgask.orchestration.Gap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** ADR-0024 §4: the asker reads the answer, then what it doesn't cover. */
class CaseResultNoticeTest {

    private static final Gap SALES = new Gap("VP Sales", Gap.Reason.TIMED_OUT, "");

    @Test
    void theReadableAnswerIsTheTextThenTheGaps() {
        assertThat(notice(Optional.of("On track."), List.of(SALES)).readableAnswer())
                .contains("On track.\n\nNot covered:\n- VP Sales: no answer before the deadline");
    }

    @Test
    void withoutGapsItIsJustTheText() {
        assertThat(notice(Optional.of("On track."), List.of()).readableAnswer()).contains("On track.");
    }

    @Test
    void withoutAnAnswerOnlyTheGapsAreLeft() {
        assertThat(notice(Optional.empty(), List.of(SALES)).readableAnswer())
                .contains("Not covered:\n- VP Sales: no answer before the deadline");
        assertThat(notice(Optional.empty(), List.of()).readableAnswer()).isEmpty();
    }

    private static CaseResultNotice notice(Optional<String> answer, List<Gap> gaps) {
        return new CaseResultNotice(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), "partially_answered",
                answer, Map.of(), gaps);
    }
}
