package com.orgask.orchestration.workflow;

import java.util.UUID;

/**
 * The next step after a person missed their SLA.
 *
 * <p>Workflow payloads are serialized by Jackson: records here must not have extra {@code getX()} or
 * {@code isX()} methods, which Jackson would write as properties it then cannot read back.
 *
 * @param requestId the request to notify next; null when escalation is exhausted
 * @param reminder  true if the same person is reminded, false if someone else is now asked
 */
public record Escalation(UUID requestId, boolean reminder, long slaMillis) {

    public static Escalation exhausted() {
        return new Escalation(null, false, 0);
    }
}
