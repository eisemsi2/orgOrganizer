package com.orgask.orchestration.agents;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.net.URI;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** ADR-0025 §7: a token only ever travels over https, and configured headers can't carry credentials. */
class ToolServerTest {

    @ParameterizedTest
    @ValueSource(strings = {"https://api.githubcopilot.com/mcp/", "http://localhost:8931/mcp", "http://127.0.0.1:9/mcp",
            "http://[::1]:9/mcp"})
    void acceptsHttpsAndLoopbackHttp(String endpoint) {
        assertThatCode(() -> server(endpoint, Map.of())).doesNotThrowAnyException();
    }

    @ParameterizedTest
    @ValueSource(strings = {"http://api.githubcopilot.com/mcp/", "ftp://example.com/mcp", "/mcp",
            "https://user:pass@example.com/mcp", "http://localhost.example.com/mcp"})
    void refusesEndpointsThatCouldExposeAToken(String endpoint) {
        assertThatThrownBy(() -> server(endpoint, Map.of())).isInstanceOf(IllegalArgumentException.class);
    }

    @ParameterizedTest
    @ValueSource(strings = {"Authorization", "authorization", "Proxy-Authorization", "Cookie", "Mcp-Session-Id"})
    void headersCantSetCredentialsOrSessionState(String header) {
        assertThatThrownBy(() -> server("https://example.com/mcp", Map.of(header, "x")))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @ParameterizedTest
    @ValueSource(strings = {"X-MCP-Readonly", "X-MCP-Toolsets"})
    void allowsOrdinaryHeaders(String header) {
        assertThatCode(() -> server("https://example.com/mcp", Map.of(header, "true"))).doesNotThrowAnyException();
    }

    private static ToolServer server(String endpoint, Map<String, String> headers) {
        return new ToolServer(UUID.randomUUID(), "GitHub", URI.create(endpoint), headers);
    }
}
