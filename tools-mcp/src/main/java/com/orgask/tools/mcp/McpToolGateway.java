package com.orgask.tools.mcp;

import com.orgask.orchestration.agents.ToolCallResult;
import com.orgask.orchestration.agents.ToolCredential;
import com.orgask.orchestration.agents.ToolGateway;
import com.orgask.orchestration.agents.ToolGatewayException;
import com.orgask.orchestration.agents.ToolServer;
import com.orgask.orchestration.agents.ToolSession;
import com.orgask.orchestration.agents.ToolSpec;
import io.modelcontextprotocol.client.McpClient;
import io.modelcontextprotocol.client.McpSyncClient;
import io.modelcontextprotocol.client.transport.HttpClientStreamableHttpTransport;
import io.modelcontextprotocol.client.transport.McpHttpClientTransportAuthorizationException;
import io.modelcontextprotocol.spec.McpError;
import io.modelcontextprotocol.spec.McpSchema;
import io.modelcontextprotocol.spec.McpTransportException;
import java.net.URI;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeoutException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * {@link ToolGateway} over MCP's Streamable HTTP transport, with the official Java SDK (ADR-0025 §7).
 *
 * <p>Every request carries the user's token as {@code Authorization: Bearer} and the server's configured headers.
 * SDK failures never leave this class: they become a {@link ToolGatewayException} or an error result with a fixed
 * message and <b>no cause</b>, because the SDK's exceptions can hold a snapshot of the request, Authorization header
 * included, and Temporal records an activity failure's cause chain in the workflow history.
 */
public final class McpToolGateway implements ToolGateway {

    /** Pages of tools read from one server: far more than any real server sends, so a hostile one can't loop us. */
    static final int MAX_TOOL_PAGES = 20;

    private static final Logger log = LoggerFactory.getLogger(McpToolGateway.class);

    /** The largest single message read from a server; tool output is cut far below this anyway (ADR-0025 §3). */
    private static final int MAX_MESSAGE_BYTES = 4 * 1024 * 1024;
    private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(10);

    @Override
    public ToolSession open(ToolServer server, ToolCredential credential, Duration requestTimeout) {
        URI url = server.endpoint();
        String path = url.getRawPath() == null || url.getRawPath().isEmpty() ? "/" : url.getRawPath();
        HttpClientStreamableHttpTransport transport = HttpClientStreamableHttpTransport
                .builder(url.getScheme() + "://" + url.getRawAuthority())
                .endpoint(url.getRawQuery() == null ? path : path + "?" + url.getRawQuery())
                .connectTimeout(CONNECT_TIMEOUT)
                .maxResponseSize(MAX_MESSAGE_BYTES)
                .addHttpRequestCustomizer((request, method, endpoint, body, context) -> {
                    server.headers().forEach(request::header);
                    request.header("Authorization", "Bearer " + credential.reveal());
                })
                .build();
        McpSyncClient client = McpClient.sync(transport)
                .clientInfo(McpSchema.Implementation.builder("orgask", "0").build())
                .initializationTimeout(requestTimeout)
                .requestTimeout(requestTimeout)
                .build();
        try {
            client.initialize();
        } catch (RuntimeException e) {
            closeQuietly(client);
            throw failure(server, "connecting", e);
        }
        return new Session(server, client);
    }

    private static final class Session implements ToolSession {

        private final ToolServer server;
        private final McpSyncClient client;

        Session(ToolServer server, McpSyncClient client) {
            this.server = server;
            this.client = client;
        }

        @Override
        public List<ToolSpec> tools() {
            List<ToolSpec> tools = new ArrayList<>();
            java.util.Set<String> seen = new java.util.HashSet<>();
            try {
                String cursor = null;
                for (int pages = 1; ; pages++) {
                    // listTools() with no cursor follows every page itself, unbounded: ask page by page instead.
                    McpSchema.ListToolsResult page = client.listTools(cursor);
                    for (McpSchema.Tool tool : page.tools()) {
                        tools.add(new ToolSpec(tool.name(), tool.description(), tool.inputSchema()));
                    }
                    cursor = page.nextCursor();
                    if (cursor == null || cursor.isEmpty()) {
                        return tools;
                    }
                    if (pages >= MAX_TOOL_PAGES || !seen.add(cursor)) {
                        // A cursor seen before, or more pages than any real server sends: don't loop forever.
                        log.warn("Tool server {} kept paging its tool list; skipped", server.name());
                        throw new ToolGatewayException(ToolGatewayException.Kind.PROTOCOL,
                                "tool server %s never finished listing its tools".formatted(server.name()));
                    }
                }
            } catch (ToolGatewayException e) {
                throw e;
            } catch (RuntimeException e) {
                throw failure(server, "listing tools", e);
            }
        }

        @Override
        public ToolCallResult call(String tool, Map<String, Object> arguments) {
            McpSchema.CallToolResult result;
            try {
                result = client.callTool(McpSchema.CallToolRequest.builder(tool).arguments(arguments).build());
            } catch (RuntimeException e) {
                if (causedBy(e, TimeoutException.class)) {
                    return new ToolCallResult(ToolCallResult.Outcome.TIMED_OUT, "the tool didn't answer in time");
                }
                ToolGatewayException failure = failure(server, "calling " + tool, e);
                return new ToolCallResult(ToolCallResult.Outcome.ERROR, "the tool server failed: " + failure.kind());
            }
            return new ToolCallResult(Boolean.TRUE.equals(result.isError())
                    ? ToolCallResult.Outcome.ERROR : ToolCallResult.Outcome.OK, text(result));
        }

        @Override
        public void close() {
            closeQuietly(client);
        }
    }

    /**
     * The text content, one item per line, including the text of embedded resources: that is how GitHub sends a file
     * (#52). Anything else (images, binary files, links) is counted, not passed on.
     */
    private static String text(McpSchema.CallToolResult result) {
        List<String> parts = new ArrayList<>();
        int other = 0;
        for (McpSchema.Content content : result.content()) {
            if (content instanceof McpSchema.TextContent text) {
                parts.add(text.text());
            } else if (content instanceof McpSchema.EmbeddedResource embedded
                    && embedded.resource() instanceof McpSchema.TextResourceContents file) {
                parts.add(file.text());
            } else {
                other++;
            }
        }
        if (other > 0) {
            parts.add("[%d non-text item%s left out]".formatted(other, other == 1 ? "" : "s"));
        }
        return String.join("\n", parts);
    }

    /** A fixed message and no cause: see the class comment. Logs the server's name and the exception class only. */
    private static ToolGatewayException failure(ToolServer server, String doing, RuntimeException e) {
        ToolGatewayException.Kind kind;
        if (causedBy(e, McpHttpClientTransportAuthorizationException.class) || badlyFormattedToken(e)) {
            kind = ToolGatewayException.Kind.AUTH;
        } else if (causedBy(e, McpError.class)) {
            kind = ToolGatewayException.Kind.PROTOCOL;
        } else {
            kind = ToolGatewayException.Kind.UNAVAILABLE;
        }
        log.warn("Tool server {} failed while {}: {} ({})", server.name(), doing, kind, rootClass(e));
        return new ToolGatewayException(kind, "tool server %s failed while %s: %s".formatted(server.name(), doing, kind));
    }

    /** Some servers (GitHub) answer 400 rather than 401 to a token that isn't even well formed. */
    private static boolean badlyFormattedToken(Throwable e) {
        for (Throwable t = e; t != null; t = t.getCause()) {
            if (t instanceof McpTransportException && t.getMessage() != null
                    && t.getMessage().contains("Status code:400") && t.getMessage().contains("Authorization")) {
                return true;
            }
        }
        return false;
    }

    private static boolean causedBy(Throwable e, Class<? extends Throwable> type) {
        for (Throwable t = e; t != null; t = t.getCause()) {
            if (type.isInstance(t)) {
                return true;
            }
        }
        return false;
    }

    private static String rootClass(Throwable e) {
        Throwable t = e;
        while (t.getCause() != null && t.getCause() != t) {
            t = t.getCause();
        }
        return t.getClass().getSimpleName();
    }

    private static void closeQuietly(McpSyncClient client) {
        try {
            client.closeGracefully();
        } catch (RuntimeException e) {
            log.debug("Closing a tool session failed ({})", e.getClass().getSimpleName());
        }
    }
}
