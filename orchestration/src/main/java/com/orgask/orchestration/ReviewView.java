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
 * @param groups       for a per-claim review, the held claims grouped by where their data came from (ADR-0025 §8a);
 *                     empty otherwise
 * @param goesUpTo     where the answer goes once released (ADR-0025 §8c); null when not computed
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
        boolean perClaim,
        List<Group> groups,
        GoesUpTo goesUpTo) {

    public ReviewView {
        claims = List.copyOf(claims);
        groups = List.copyOf(groups);
    }

    /** An ordinary held answer, decided as a whole. */
    public ReviewView(UUID requestId, UUID caseId, UUID taskId, String nodeTitle, String question, String status,
            Instant dueAt, Instant windowEndsAt, List<Claim> claims, int unseenClaims) {
        this(requestId, caseId, taskId, nodeTitle, question, status, dueAt, windowEndsAt, claims, unseenClaims, false);
    }

    /** A review without groups or path. */
    public ReviewView(UUID requestId, UUID caseId, UUID taskId, String nodeTitle, String question, String status,
            Instant dueAt, Instant windowEndsAt, List<Claim> claims, int unseenClaims, boolean perClaim) {
        this(requestId, caseId, taskId, nodeTitle, question, status, dueAt, windowEndsAt, claims, unseenClaims,
                perClaim, List.of(), null);
    }

    /**
     * Held claims whose data came from the same sources (ADR-0025 §8a), decided together unless a claim has its own
     * action.
     *
     * @param id          {@code g1}, {@code g2}, …, as the decision names it
     * @param label       e.g. {@code GitHub · acme/payments-api}
     * @param withSummary how many of its claims have a suggested summary; sending the group's summaries withholds
     *                    the others
     */
    public record Group(String id, String label, List<UUID> claimIds, int withSummary) {

        public Group {
            claimIds = List.copyOf(claimIds);
        }
    }

    /**
     * One claim of the held answer.
     *
     * @param held       whether the decision covers it (a rewrite replaces it)
     * @param confidence for a conflict, how sure the model is that the claims contradict each other (0–1); shown,
     *                   never used to decide (ADR-0022 §2); null for other claims
     * @param evidence   for a claim from tool data, the calls and passages it rests on; empty otherwise
     * @param summary    the agent's suggested safe version, offered as "Send summary" (ADR-0025 §8b); null if none
     * @param groupId    the group a held tool claim belongs to; null otherwise
     */
    public record Claim(UUID claimId, String text, String label, List<String> categories, List<String> sources,
            boolean held, Double confidence, List<EvidenceView> evidence, String summary, String groupId) {

        public Claim {
            categories = List.copyOf(categories);
            sources = List.copyOf(sources);
            evidence = List.copyOf(evidence);
        }

        /** A claim with evidence but no summary or group. */
        public Claim(UUID claimId, String text, String label, List<String> categories, List<String> sources,
                boolean held, Double confidence, List<EvidenceView> evidence) {
            this(claimId, text, label, categories, sources, held, confidence, evidence, null, null);
        }

        /** A claim with no tool evidence. */
        public Claim(UUID claimId, String text, String label, List<String> categories, List<String> sources,
                boolean held, Double confidence) {
            this(claimId, text, label, categories, sources, held, confidence, List.of());
        }
    }
}
