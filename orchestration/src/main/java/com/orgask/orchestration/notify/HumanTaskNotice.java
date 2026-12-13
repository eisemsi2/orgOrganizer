package com.orgask.orchestration.notify;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * A request for a person to answer at a node, or to review a held answer there (ADR-0022).
 *
 * @param reminder true when this repeats an earlier notice after the SLA ran out
 * @param review   true for a review of a held answer; {@code question} is then the question the node answered
 */
public record HumanTaskNotice(
        UUID tenantId,
        UUID requestId,
        UUID recipientUserId,
        UUID caseId,
        String nodeTitle,
        String question,
        Instant dueAt,
        boolean reminder,
        boolean review) {

    public HumanTaskNotice {
        Objects.requireNonNull(tenantId, "tenantId");
        Objects.requireNonNull(requestId, "requestId");
        Objects.requireNonNull(recipientUserId, "recipientUserId");
        Objects.requireNonNull(caseId, "caseId");
        Objects.requireNonNull(nodeTitle, "nodeTitle");
        Objects.requireNonNull(question, "question");
        Objects.requireNonNull(dueAt, "dueAt");
    }

    /** A request to answer a question. */
    public HumanTaskNotice(UUID tenantId, UUID requestId, UUID recipientUserId, UUID caseId, String nodeTitle,
            String question, Instant dueAt, boolean reminder) {
        this(tenantId, requestId, recipientUserId, caseId, nodeTitle, question, dueAt, reminder, false);
    }
}
