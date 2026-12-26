package com.orgask.orchestration.agents;

import com.orgask.core.SensitivityLabel;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * What a node's holder allowed its agent on one MCP server (ADR-0025 §2, {@code node_tools}): the tools, the scopes
 * every call must match, and the label of what comes back.
 *
 * @param allowedTools the tool names the agent may call; never empty (there is no "every tool")
 * @param scopes       argument values a call must match one of, e.g. {@code {owner: acme, repo: payments-api}}; every
 *                     scope names the same arguments. Empty: the server's tools take no resource arguments
 */
public record ToolGrant(
        UUID serverId,
        String serverName,
        Set<String> allowedTools,
        List<Map<String, String>> scopes,
        SensitivityLabel label) {

    public ToolGrant {
        Objects.requireNonNull(serverId, "serverId");
        Objects.requireNonNull(serverName, "serverName");
        Objects.requireNonNull(label, "label");
        allowedTools = Set.copyOf(allowedTools);
        if (allowedTools.isEmpty() || allowedTools.stream().anyMatch(String::isBlank)) {
            throw new IllegalArgumentException("a tool grant lists at least one tool, none blank");
        }
        scopes = scopes.stream().map(Map::copyOf).toList();
        if (scopes.stream().anyMatch(Map::isEmpty)) {
            throw new IllegalArgumentException("a scope names at least one argument");
        }
        if (scopes.stream().map(Map::keySet).distinct().count() > 1) {
            throw new IllegalArgumentException("every scope names the same arguments");
        }
    }

    /** The argument names every call must match; empty without scopes. */
    public Set<String> scopedArguments() {
        return scopes.isEmpty() ? Set.of() : scopes.getFirst().keySet();
    }
}
