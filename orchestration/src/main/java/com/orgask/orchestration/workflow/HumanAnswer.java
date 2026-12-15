package com.orgask.orchestration.workflow;

import java.util.UUID;

/**
 * A person's reply to a human request, delivered to the task workflow as a signal.
 *
 * @param text     the answer, or the reason for declining; null when approving a draft
 * @param approve  true to send the request's draft up as it is (ADR-0023, {@code approve_draft} requests only).
 *                 Signals recorded before ADR-0023 have no such field and read as false.
 */
public record HumanAnswer(UUID requestId, UUID userId, String text, boolean declined, boolean approve) {

    public HumanAnswer(UUID requestId, UUID userId, String text, boolean declined) {
        this(requestId, userId, text, declined, false);
    }

    /** Approves the draft of an {@code approve_draft} request. */
    public static HumanAnswer approval(UUID requestId, UUID userId) {
        return new HumanAnswer(requestId, userId, null, false, true);
    }
}
