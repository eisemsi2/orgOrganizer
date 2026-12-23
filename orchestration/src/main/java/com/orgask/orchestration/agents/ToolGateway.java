package com.orgask.orchestration.agents;

import java.time.Duration;

/**
 * Reaches tool servers for an agent (ADR-0025 §7). The MCP implementation lives in the {@code tools-mcp} module, the
 * only code that touches the MCP SDK; this seam keeps the agent loop plain Java and testable without a network.
 * Implementations do network I/O: never call one while holding a database transaction.
 */
public interface ToolGateway {

    /**
     * Connects to a server as one user, for one agent answer.
     *
     * @param requestTimeout the longest any single request may take
     * @throws ToolGatewayException if the server can't be reached or refuses the credential
     */
    ToolSession open(ToolServer server, ToolCredential credential, Duration requestTimeout);
}
