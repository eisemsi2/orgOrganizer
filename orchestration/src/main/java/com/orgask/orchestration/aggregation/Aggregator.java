package com.orgask.orchestration.aggregation;

import com.orgask.orchestration.ClaimDraft;
import com.orgask.orchestration.Gap;
import com.orgask.orchestration.QuestionPart;
import com.orgask.orchestration.StoredClaim;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Deterministic aggregation (FR-B4): lists each node's answer, reports what is missing as gaps (ADR-0024),
 * and carries every child claim up unchanged with a provenance link. Labels and categories are copied, so
 * aggregation can never lower them (the database enforces the same rule). Used when the tenant has no model, and as
 * the fallback of {@link LlmAggregator} (ADR-0021).
 */
public final class Aggregator {

    /** The answer of a node that passed the question on and got nothing back. */
    private static final String NO_ANSWERS = "No answers.";

    public AggregatedAnswer aggregate(List<ChildResult> children) {
        List<ChildResult> answered = children.stream().filter(ChildResult::answered).toList();

        StringBuilder text = new StringBuilder();
        if (answered.isEmpty()) {
            text.append(NO_ANSWERS);
        } else {
            text.append("Answers from %d of %d node%s:".formatted(
                    answered.size(), children.size(), children.size() == 1 ? "" : "s"));
            for (ChildResult child : answered) {
                text.append("\n\n- ").append(child.nodeTitle()).append(": ")
                        .append(indent(child.answer().orElse("")));
            }
        }
        List<ClaimDraft> claims = new ArrayList<>();
        answered.forEach(child -> claims.addAll(carried(child)));
        List<Gap> gaps = gapsOf(children);
        return new AggregatedAnswer(kind(children, gaps), text.toString(), claims, List.of(), gaps);
    }

    /** {@code declined} when no child answered, else {@code partial} when there is any gap, else {@code answer}. */
    static String kind(List<ChildResult> children, List<Gap> gaps) {
        boolean anyAnswered = children.stream().anyMatch(ChildResult::answered);
        boolean anyGaps = !gaps.isEmpty();
        return !anyAnswered ? "declined" : anyGaps ? "partial" : "answer";
    }

    /**
     * What is missing below this node (ADR-0024 §3), in order: every child's own gaps, child by child, then one gap
     * for each child that did not answer ({@code declined} with its reason, {@code timed_out}, {@code failed}).
     * A child that only passed the question on adds none: the gaps from below already say who didn't answer (#54).
     * A part one child asked nobody about is no gap if another child was asked about it.
     */
    public static List<Gap> gapsOf(List<ChildResult> children) {
        List<Gap> gaps = new ArrayList<>();
        for (ChildResult child : children) {
            for (Gap gap : child.gaps()) {
                if (gap.reason() != Gap.Reason.NOT_ASKED || !covers(gaps, gap.text()) && !askedElsewhere(gap, child, children)) {
                    gaps.add(gap);
                }
            }
        }
        for (ChildResult child : children) {
            // A child that went up as nothing but withheld statements (ADR-0025 §4) already says so in its own gap.
            boolean reportedAsWithheld = child.gaps().stream()
                    .anyMatch(gap -> gap.reason() == Gap.Reason.WITHHELD && gap.node().equals(child.nodeTitle()));
            if (!child.answered() && !reportedAsWithheld && !onlyPassedOn(child)) {
                Gap.Reason reason = switch (child.outcome()) {
                    case "declined" -> Gap.Reason.DECLINED;
                    case "timed_out" -> Gap.Reason.TIMED_OUT;
                    case "failed" -> Gap.Reason.FAILED;
                    default -> Gap.Reason.FAILED;
                };
                // Only a decline's answer is its reason; for the others it may be an unrelated routing reason.
                String text = reason == Gap.Reason.DECLINED ? child.answer().orElse("") : "";
                gaps.add(Gap.of(child.nodeTitle(), reason, text));
            }
        }
        return gaps;
    }

    /** Another child was asked about this part and didn't leave it out as well (ADR-0024 §3a): then somebody was asked. */
    private static boolean askedElsewhere(Gap part, ChildResult from, List<ChildResult> children) {
        return children.stream().filter(child -> child != from).anyMatch(child ->
                QuestionPart.copiedFrom(child.question(), part.text()).isPresent() && !mayCover(child.gaps(), part.text()));
    }

    /** Whether a part already listed as not asked contains this one. */
    private static boolean covers(List<Gap> gaps, String part) {
        return gaps.stream().anyMatch(gap -> gap.reason() == Gap.Reason.NOT_ASKED
                && QuestionPart.copiedFrom(gap.text(), part).isPresent());
    }

    /** The same, but a part listed without its text may be this one. */
    private static boolean mayCover(List<Gap> gaps, String part) {
        return covers(gaps, part)
                || gaps.stream().anyMatch(gap -> gap.reason() == Gap.Reason.NOT_ASKED && gap.text().isBlank());
    }

    /** Nobody at this child declined: its answer is the roll-up of reports that all left a gap instead. */
    private static boolean onlyPassedOn(ChildResult child) {
        return child.outcome().equals("declined") && !child.gaps().isEmpty()
                && child.answer().filter(NO_ANSWERS::equals).isPresent();
    }

    /** A child's claims, unchanged, each deriving from the original and naming the child. */
    static List<ClaimDraft> carried(ChildResult child) {
        List<ClaimDraft> claims = new ArrayList<>();
        for (StoredClaim claim : child.claims()) {
            claims.add(new ClaimDraft(claim.text(), claim.label(), claim.categories(),
                    List.of(nodeSource(child.nodeTitle())), List.of(claim.id()), claim.answersQuestion()));
        }
        return claims;
    }

    static Map<String, String> nodeSource(String title) {
        return Map.of("type", "node", "title", title);
    }

    private static String indent(String answer) {
        return answer.strip().replace("\n", "\n  ");
    }
}
