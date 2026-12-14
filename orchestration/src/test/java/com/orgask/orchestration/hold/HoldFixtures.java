package com.orgask.orchestration.hold;

import com.orgask.core.SensitivityLabel;
import com.orgask.orchestration.ClaimDraft;
import com.orgask.orchestration.aggregation.AggregatedAnswer;
import com.orgask.orchestration.aggregation.Conflict;
import java.util.List;
import java.util.UUID;

/**
 * A typical conflicted aggregation at VP Engineering:
 * <pre>
 * 0  "The launch is on track."          derives from FRONTEND
 * 1  "Two blockers are open."           derives from QA
 * 2  "Alice is on call this week."      derives from BACKEND
 * 3  conflict: "Frontend says on track; QA says two blockers are open."  derives from FRONTEND, QA
 * </pre>
 */
final class HoldFixtures {

    static final UUID FRONTEND = UUID.fromString("00000000-0000-7000-8000-000000000001");
    static final UUID QA = UUID.fromString("00000000-0000-7000-8000-000000000002");
    static final UUID BACKEND = UUID.fromString("00000000-0000-7000-8000-000000000003");

    private HoldFixtures() {
    }

    static ClaimDraft claim(String text, UUID... derivedFrom) {
        return new ClaimDraft(text, SensitivityLabel.INTERNAL, List.of(), List.of(), List.of(derivedFrom));
    }

    static AggregatedAnswer conflictedAnswer() {
        return new AggregatedAnswer("answer", "(rendered text)", List.of(
                claim("The launch is on track.", FRONTEND),
                claim("Two blockers are open.", QA),
                claim("Alice is on call this week.", BACKEND),
                claim("Frontend says on track; QA says two blockers are open.", FRONTEND, QA)));
    }

    static HoldInput conflicted() {
        return new HoldInput(conflictedAnswer(), List.of(new Conflict(3, 0.9)));
    }

    static HoldInput calm() {
        return new HoldInput(new AggregatedAnswer("answer", "(rendered text)", List.of(
                claim("The launch is on track.", FRONTEND),
                claim("Alice is on call this week.", BACKEND))), List.of());
    }
}
