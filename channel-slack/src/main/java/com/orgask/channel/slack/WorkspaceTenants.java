package com.orgask.channel.slack;

import com.orgask.core.TenantId;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Supplier;

/**
 * Which tenant a Slack workspace belongs to (ADR-0020). Today one installation serves one workspace and one tenant; a
 * lookup table replaces this when a company has several workspaces (open question Q15).
 */
public interface WorkspaceTenants {

    /** The tenant for a workspace; empty if this installation doesn't serve it, or has no company yet. */
    Optional<TenantId> tenantFor(String teamId);

    /** Whether this installation serves the workspace. If not, its messages are ignored without a reply. */
    boolean serves(String teamId);

    /** @param company the company, empty as long as there is none (see {@link ServedCompany}) */
    static WorkspaceTenants single(String workspaceId, Supplier<Optional<TenantId>> company) {
        Objects.requireNonNull(workspaceId, "workspaceId");
        Objects.requireNonNull(company, "company");
        return new WorkspaceTenants() {
            @Override
            public Optional<TenantId> tenantFor(String teamId) {
                return serves(teamId) ? company.get() : Optional.empty();
            }

            @Override
            public boolean serves(String teamId) {
                return workspaceId.equals(teamId);
            }
        };
    }
}
