package com.orgask.channel.slack;

import com.orgask.core.TenantId;
import java.util.Objects;
import java.util.Optional;

/**
 * Which tenant a Slack workspace belongs to (ADR-0020). Today one installation serves one workspace and one tenant,
 * from configuration; a lookup table replaces this when a company has several workspaces (open question Q15).
 */
@FunctionalInterface
public interface WorkspaceTenants {

    /** The tenant for a workspace, or empty if this installation doesn't serve it: then nothing is done. */
    Optional<TenantId> tenantFor(String teamId);

    /** One configured workspace and its tenant. */
    static WorkspaceTenants single(String workspaceId, TenantId tenant) {
        Objects.requireNonNull(workspaceId, "workspaceId");
        Objects.requireNonNull(tenant, "tenant");
        return teamId -> workspaceId.equals(teamId) ? Optional.of(tenant) : Optional.empty();
    }
}
