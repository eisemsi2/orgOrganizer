package com.orgask.orchestration.aggregation;

import com.orgask.orchestration.ClaimDraft;
import com.orgask.orchestration.StoredClaim;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Deterministic v0 aggregation (FR-B4): lists each node's answer, reports the nodes that did not answer,
 * and carries every child claim up unchanged with a provenance link. Labels and categories are copied, so
 * aggregation can never lower them (the database enforces the same rule). The LLM aggregator, with
 * contradiction detection and compression, replaces the text part later.
 */
public final class Aggregator {

    public AggregatedAnswer aggregate(List<ChildResult> children) {
        List<ChildResult> answered = children.stream().filter(ChildResult::answered).toList();
        List<ChildResult> missing = children.stream().filter(child -> !child.answered()).toList();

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
        if (!missing.isEmpty()) {
            text.append("\n\nNo answer from:");
            for (ChildResult child : missing) {
                text.append("\n- ").append(child.nodeTitle()).append(" (").append(describe(child)).append(')');
            }
        }

        List<ClaimDraft> claims = new ArrayList<>();
        for (ChildResult child : answered) {
            for (StoredClaim claim : child.claims()) {
                claims.add(new ClaimDraft(
                        claim.text(),
                        claim.label(),
                        claim.categories(),
                        List.of(Map.of("type", "node", "title", child.nodeTitle())),
                        List.of(claim.id())));
            }
        }

        String kind = answered.isEmpty() ? "declined" : missing.isEmpty() ? "answer" : "partial";
        return new AggregatedAnswer(kind, text.toString(), claims);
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
