package com.orgask.orchestration;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * A hybrid node's draft as the person asked about it sees it (ADR-0023 §5): to approve ({@code approve_draft}), or
 * as notes for their own answer ({@code answer}, L1). It comes from their own node's agent, so every claim is shown.
 *
 * @param kind       {@code approve_draft} or {@code answer}
 * @param confidence how sure the agent was, if it said; null otherwise
 */
public record DraftView(
        UUID requestId,
        UUID caseId,
        UUID taskId,
        String nodeTitle,
        String question,
        String kind,
        String status,
        Instant dueAt,
        String text,
        Double confidence,
        List<Claim> claims,
        List<GapView> gaps) {

    public DraftView {
        claims = List.copyOf(claims);
        gaps = List.copyOf(gaps);
    }

    /**
     * One statement of the draft, with how sensitive it is.
     *
     * @param evidence for a statement from tool data, the calls and passages it rests on (ADR-0025 §5); empty otherwise
     */
    public record Claim(String text, String label, List<String> categories, List<EvidenceView> evidence) {

        public Claim {
            categories = List.copyOf(categories);
            evidence = List.copyOf(evidence);
        }

        /** A statement with no tool evidence. */
        public Claim(String text, String label, List<String> categories) {
            this(text, label, categories, List.of());
        }
    }
}
