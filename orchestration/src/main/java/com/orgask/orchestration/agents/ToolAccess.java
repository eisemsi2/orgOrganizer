package com.orgask.orchestration.agents;

import java.util.Objects;
import java.util.UUID;

/**
 * One server an agent may use for one answer (ADR-0025 §1–2): where it is, what the holder granted, and the
 * holder's own credential. Built inside the agent activity and never part of a workflow payload, so the credential
 * never reaches Temporal history.
 *
 * @param userId the node's holder, whose credential this is and who made the grant
 */
public record ToolAccess(ToolServer server, ToolGrant grant, UUID userId, ToolCredential credential) {

    public ToolAccess {
        Objects.requireNonNull(server, "server");
        Objects.requireNonNull(grant, "grant");
        Objects.requireNonNull(userId, "userId");
        Objects.requireNonNull(credential, "credential");
        if (!server.id().equals(grant.serverId())) {
            throw new IllegalArgumentException("the grant is for another server");
        }
    }
}
