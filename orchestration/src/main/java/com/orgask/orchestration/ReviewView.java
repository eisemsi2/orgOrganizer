package com.orgask.orchestration;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * A held answer as its reviewer sees it (ADR-0022 §3): the question and the claims they may see, never the
 * aggregated text, which quotes every claim.
 *
 * @param windowEndsAt when the timeout action applies if nobody decides
 * @param unseenClaims how many held claims the reviewer may not see; they go up unreviewed with a note (AC10)
 * @param perClaim     decided claim by claim ({@link HumanTaskService#decideClaims}): the hold keeps tool data its
 *                     holder fetched (ADR-0025 §5), and approve and rewrite don't apply. A claim left undecided is
 *                     withheld.
 */
public record ReviewView(
        UUID requestId,
        UUID caseId,
        UUID taskId,
        String nodeTitle,
        String question,
        String status,
        Instant dueAt,
        Instant windowEndsAt,
        List<Claim> claims,
        int unseenClaims,
        boolean perClaim) {

    public ReviewView {
        claims = List.copyOf(claims);
    }

    /** An ordinary held answer, decided as a whole. */
    public ReviewView(UUID requestId, UUID caseId, UUID taskId, String nodeTitle, String question, String status,
            Instant dueAt, Instant windowEndsAt, List<Claim> claims, int unseenClaims) {
        this(requestId, caseId, taskId, nodeTitle, question, status, dueAt, windowEndsAt, claims, unseenClaims, false);
    }

    /**
     * One claim of the held answer.
     *
     * @param held       whether the decision covers it (a rewrite replaces it)
     * @param confidence for a conflict, how sure the model is that the claims contradict each other (0–1); shown,
     *                   never used to decide (ADR-0022 §2); null for other claims
     * @param evidence   for a claim from tool data, the calls and passages it rests on; empty otherwise
     */
    public record Claim(UUID claimId, String text, String label, List<String> categories, List<String> sources,
            boolean held, Double confidence, List<EvidenceView> evidence) {

        public Claim {
            categories = List.copyOf(categories);
            sources = List.copyOf(sources);
            evidence = List.copyOf(evidence);
        }

        /** A claim with no tool evidence. */
        public Claim(UUID claimId, String text, String label, List<String> categories, List<String> sources,
                boolean held, Double confidence) {
            this(claimId, text, label, categories, sources, held, confidence, List.of());
        }
    }
}
