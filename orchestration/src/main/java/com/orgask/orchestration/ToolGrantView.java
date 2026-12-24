package com.orgask.orchestration;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * A node's tool setup on one server, for those who may configure the node (ADR-0025 §6). Never a secret.
 *
 * @param active              granted by the node's current holder, so the agent uses it; a grant by a former holder
 *                            does nothing
 * @param holderHasCredential whether the granting holder has a token bound for the server
 */
public record ToolGrantView(UUID serverId, String serverName, Set<String> allowedTools,
        List<Map<String, String>> allowedScopes, String label, UUID grantedBy, Instant grantedAt, boolean active,
        boolean holderHasCredential) {}
