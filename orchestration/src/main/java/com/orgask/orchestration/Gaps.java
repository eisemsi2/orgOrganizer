package com.orgask.orchestration;

import java.util.List;
import java.util.Optional;

/** Renders gaps for people (ADR-0024 §4): the one place that writes the "Not covered:" section. */
public final class Gaps {

    /** How many gaps the section lists; the rest are counted ("and 3 more"). All are still stored. */
    public static final int MAX_SHOWN = 10;

    private Gaps() {}

    /**
     * The "Not covered:" section, or empty when there are no gaps:
     *
     * <pre>
     * Not covered:
     * - Frontend lead: the outcome of the accessibility review
     * - Legal declined: not our area
     * - Sales: no answer before the deadline
     * - Billing: failed
     * - Nobody was asked about: who orders the laptops?
     * - and 3 more
     * </pre>
     */
    public static Optional<String> render(List<Gap> gaps) {
        if (gaps.isEmpty()) {
            return Optional.empty();
        }

        StringBuilder sb = new StringBuilder("Not covered:\n");
        gaps.stream().limit(MAX_SHOWN).map((gap) -> {
            String line = switch (gap.reason()) {
                case NOT_COVERED -> gap.node() + (gap.text().isBlank() ? ": not covered" : ": " + gap.text());
                case DECLINED -> gap.node() + (gap.text().isBlank() ? " declined" : " declined: " + gap.text());
                case TIMED_OUT -> gap.node() + ": no answer before the deadline";
                case FAILED -> gap.node() + ": failed";
                case WITHHELD -> gap.node() + ": " + gap.text();
                // Without the node: it passed the rest on, and naming it would read as if it couldn't answer.
                case NOT_ASKED -> gap.text().isBlank() ? "Nobody was asked about one part of the question"
                        : "Nobody was asked about: " + gap.text();
            };
            return "- " + line + "\n";
        }).forEach(sb::append);
        if (gaps.size() > MAX_SHOWN) {
            sb.append("- and ").append(gaps.size() - MAX_SHOWN).append(" more");
        }
        else {
            sb.setLength(sb.length() - 1); // remove the last newline
        }
        return Optional.of(sb.toString());
    }
}
