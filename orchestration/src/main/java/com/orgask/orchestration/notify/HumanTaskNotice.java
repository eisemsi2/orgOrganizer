package com.orgask.orchestration.notify;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * A request for a person to answer at a node.
 *
 * @param reminder true when this repeats an earlier notice after the SLA ran out
 */
public record HumanTaskNotice(
        UUID tenantId,
        UUID requestId,
        UUID recipientUserId,
        UUID caseId,
        String nodeTitle,
        String question,
        Instant dueAt,
        boolean reminder) {

    public HumanTaskNotice {
        Objects.requireNonNull(tenantId, "tenantId");
        Objects.requireNonNull(requestId, "requestId");
        Objects.requireNonNull(recipientUserId, "recipientUserId");
        Objects.requireNonNull(caseId, "caseId");
        Objects.requireNonNull(nodeTitle, "nodeTitle");
        Objects.requireNonNull(question, "question");
        Objects.requireNonNull(dueAt, "dueAt");
    }
}
