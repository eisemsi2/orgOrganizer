package com.orgask.orchestration.aggregation;

import com.orgask.orchestration.ClaimDraft;
import com.orgask.orchestration.StoredClaim;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Deterministic aggregation (FR-B4): lists each node's answer, reports the nodes that did not answer,
 * and carries every child claim up unchanged with a provenance link. Labels and categories are copied, so
 * aggregation can never lower them (the database enforces the same rule). Used when the tenant has no model, and as
 * the fallback of {@link LlmAggregator} (ADR-0021).
 */
public final class Aggregator {

    public AggregatedAnswer aggregate(List<ChildResult> children) {
        List<ChildResult> answered = children.stream().filter(ChildResult::answered).toList();

        StringBuilder text = new StringBuilder();
        if (answered.isEmpty()) {
            text.append("No answers.");
        } else {
            text.append("Answers from %d of %d node%s:".formatted(
                    answered.size(), children.size(), children.size() == 1 ? "" : "s"));
            for (ChildResult child : answered) {
                text.append("\n\n- ").append(child.nodeTitle()).append(": ")
                        .append(indent(child.answer().orElse("")));
            }
        }
        gaps(children).ifPresent(gaps -> text.append("\n\n").append(gaps));

        List<ClaimDraft> claims = new ArrayList<>();
        answered.forEach(child -> claims.addAll(carried(child)));
        return new AggregatedAnswer(kind(children), text.toString(), claims);
    }

    /** {@code answer} when every child answered, {@code partial} when some did, {@code declined} when none did. */
    static String kind(List<ChildResult> children) {
        boolean anyAnswered = children.stream().anyMatch(ChildResult::answered);
        boolean allAnswered = children.stream().allMatch(ChildResult::answered);
        return !anyAnswered ? "declined" : allAnswered ? "answer" : "partial";
    }

    /** "No answer from:" and the children that did not answer, with why; empty when all answered. */
    public static Optional<String> gaps(List<ChildResult> children) {
        List<ChildResult> missing = children.stream().filter(child -> !child.answered()).toList();
        if (missing.isEmpty()) {
            return Optional.empty();
        }
        StringBuilder text = new StringBuilder("No answer from:");
        for (ChildResult child : missing) {
            text.append("\n- ").append(child.nodeTitle()).append(" (").append(describe(child)).append(')');
        }
        return Optional.of(text.toString());
    }

    /** A child's claims, unchanged, each deriving from the original and naming the child. */
    static List<ClaimDraft> carried(ChildResult child) {
        List<ClaimDraft> claims = new ArrayList<>();
        for (StoredClaim claim : child.claims()) {
            claims.add(new ClaimDraft(claim.text(), claim.label(), claim.categories(),
                    List.of(nodeSource(child.nodeTitle())), List.of(claim.id())));
        }
        return claims;
    }

    static Map<String, String> nodeSource(String title) {
        return Map.of("type", "node", "title", title);
    }

    private static String describe(ChildResult child) {
        return switch (child.outcome()) {
            case "declined" -> child.answer().map(reason -> "declined: " + reason).orElse("declined");
            case "timed_out" -> "no answer before the deadline";
            default -> child.outcome().replace('_', ' ');
        };
    }

    private static String indent(String answer) {
        return answer.strip().replace("\n", "\n  ");
    }
}
