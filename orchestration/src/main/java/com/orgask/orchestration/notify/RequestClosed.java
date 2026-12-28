package com.orgask.orchestration.notify;

import java.util.Objects;
import java.util.UUID;

/**
 * A request someone was notified about closed without them (#17): past its deadline, answered or decided by someone
 * else, or its part of the case stopped. A chat channel replaces the message's buttons with why. Escalation is not a
 * close: the original recipient can still answer until someone does.
 */
public record RequestClosed(UUID tenantId, UUID requestId, Reason reason) {

    public enum Reason {
        /** The deadline passed with no answer or decision. */
        EXPIRED,
        /** Someone else answered or decided (e.g. the manager it was escalated to). */
        CANCELLED,
        /** Its part of the case couldn't continue (a delegated task failed). */
        STOPPED
    }

    public RequestClosed {
        Objects.requireNonNull(tenantId, "tenantId");
        Objects.requireNonNull(requestId, "requestId");
        Objects.requireNonNull(reason, "reason");
    }
}
