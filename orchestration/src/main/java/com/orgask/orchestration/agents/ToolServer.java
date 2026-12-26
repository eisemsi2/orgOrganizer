package com.orgask.orchestration.agents;

import java.net.URI;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * A tool server as registered by a tenant admin ({@code mcp_servers}): where it is and the extra request headers it
 * needs, such as GitHub's {@code X-MCP-Readonly}.
 *
 * <ul>
 *   <li>The endpoint is {@code https}, so a token never travels in clear text. Plain {@code http} is allowed on the
 *       loopback interface only (local servers and tests).
 *   <li>Headers are configuration, never secrets, and can't set credentials: {@code Authorization} and the like come
 *       only from the user's {@link ToolCredential}.
 * </ul>
 */
public record ToolServer(UUID id, String name, URI endpoint, Map<String, String> headers) {

    private static final Set<String> RESERVED_HEADERS = Set.of("authorization", "proxy-authorization", "cookie",
            "host", "content-length", "mcp-session-id", "mcp-protocol-version");

    public ToolServer {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(name, "name");
        Objects.requireNonNull(endpoint, "endpoint");
        headers = Map.copyOf(headers);
        if (!endpoint.isAbsolute() || endpoint.getHost() == null) {
            throw new IllegalArgumentException("a tool server endpoint is an absolute URL");
        }
        boolean loopback = Set.of("localhost", "127.0.0.1", "[::1]").contains(endpoint.getHost());
        if (!"https".equals(endpoint.getScheme()) && !("http".equals(endpoint.getScheme()) && loopback)) {
            throw new IllegalArgumentException("a tool server endpoint uses https (http only on the loopback interface)");
        }
        if (endpoint.getUserInfo() != null) {
            throw new IllegalArgumentException("a tool server endpoint can't carry credentials");
        }
        for (String header : headers.keySet()) {
            if (RESERVED_HEADERS.contains(header.toLowerCase(Locale.ROOT))) {
                throw new IllegalArgumentException("header '" + header + "' can't be configured on a tool server");
            }
        }
    }
}
