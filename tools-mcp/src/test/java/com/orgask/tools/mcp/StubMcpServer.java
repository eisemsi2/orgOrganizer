package com.orgask.tools.mcp;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Function;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * A local MCP server over Streamable HTTP (JSON responses), standing in for GitHub's: answers {@code initialize},
 * {@code tools/list} (in pages) and {@code tools/call}, and records every request's method and headers.
 */
final class StubMcpServer implements AutoCloseable {

    record Recorded(String rpcMethod, Map<String, List<String>> headers) {
        String header(String name) {
            return headers.entrySet().stream()
                    .filter(e -> e.getKey().equalsIgnoreCase(name))
                    .findFirst()
                    .map(e -> e.getValue().getFirst())
                    .orElse(null);
        }
    }

    private static final ObjectMapper JSON = JsonMapper.builder().build();

    private final HttpServer server;
    private final List<Recorded> requests = new CopyOnWriteArrayList<>();
    private volatile List<Map<String, Object>> tools = List.of();
    private volatile int pageSize = Integer.MAX_VALUE;
    private volatile String endless = "";
    private volatile Function<JsonNode, Map<String, Object>> onCall = params -> text("ok", false);
    private volatile int status = 200;
    private volatile Duration callDelay = Duration.ZERO;

    StubMcpServer() {
        try {
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        server.createContext("/mcp", this::handle);
        server.start();
    }

    URI endpoint() {
        return URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/mcp");
    }

    /** Tools as name → property names, all of type string. */
    void tools(Map<String, List<String>> toolProperties) {
        List<Map<String, Object>> list = new ArrayList<>();
        toolProperties.forEach((name, props) -> {
            Map<String, Object> properties = new LinkedHashMap<>();
            props.forEach(p -> properties.put(p, Map.of("type", "string")));
            list.add(Map.of("name", name, "description", "Does " + name,
                    "inputSchema", Map.of("type", "object", "properties", properties)));
        });
        tools = list;
    }

    void pageSize(int size) {
        pageSize = size;
    }

    /** Every page says there is another: with the same cursor ({@code repeat}) or always a new one. */
    void endlessPages(boolean repeat) {
        endless = repeat ? "repeat" : "new";
    }

    void onCall(Function<JsonNode, Map<String, Object>> handler) {
        onCall = handler;
    }

    /** Every request gets this HTTP status (e.g. 401) with an empty body. */
    void status(int status) {
        this.status = status;
    }

    void callDelay(Duration delay) {
        callDelay = delay;
    }

    List<Recorded> requests() {
        return List.copyOf(requests);
    }

    static Map<String, Object> text(String text, boolean isError) {
        return Map.of("content", List.of(Map.of("type", "text", "text", text)), "isError", isError);
    }

    private void handle(HttpExchange exchange) throws IOException {
        try (exchange) {
            if (!"POST".equals(exchange.getRequestMethod())) {
                exchange.sendResponseHeaders(405, -1);   // no SSE stream, no session to delete
                return;
            }
            JsonNode request = JSON.readTree(exchange.getRequestBody().readAllBytes());
            String method = request.path("method").asString();
            requests.add(new Recorded(method, Map.copyOf(exchange.getRequestHeaders())));
            if (status != 200) {
                exchange.sendResponseHeaders(status, -1);
                return;
            }
            if (!request.has("id")) {
                exchange.sendResponseHeaders(202, -1);   // a notification
                return;
            }
            Object result = switch (method) {
                case "initialize" -> Map.of(
                        "protocolVersion", request.path("params").path("protocolVersion").asString(),
                        "capabilities", Map.of("tools", Map.of()),
                        "serverInfo", Map.of("name", "stub-mcp", "version", "1"));
                case "tools/list" -> page(request.path("params").path("cursor").asString(""));
                case "tools/call" -> {
                    sleep(callDelay);
                    yield onCall.apply(request.path("params"));
                }
                default -> null;
            };
            ObjectNode response = JSON.createObjectNode();
            response.put("jsonrpc", "2.0");
            response.set("id", request.get("id"));
            if (result == null) {
                response.set("error", JSON.valueToTree(Map.of("code", -32601, "message", "method not found")));
            } else {
                response.set("result", JSON.valueToTree(result));
            }
            byte[] body = JSON.writeValueAsBytes(response);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
        }
    }

    private Map<String, Object> page(String cursor) {
        if (!endless.isEmpty()) {
            int n = cursor.isEmpty() ? 0 : Integer.parseInt(cursor);
            return Map.of("tools", tools, "nextCursor", endless.equals("repeat") ? "1" : String.valueOf(n + 1));
        }
        int start = cursor.isEmpty() ? 0 : Integer.parseInt(cursor);
        int end = (int) Math.min((long) start + pageSize, tools.size());
        Map<String, Object> page = new LinkedHashMap<>();
        page.put("tools", tools.subList(start, end));
        if (end < tools.size()) {
            page.put("nextCursor", String.valueOf(end));
        }
        return page;
    }

    private static void sleep(Duration delay) {
        if (delay.isZero()) {
            return;
        }
        try {
            Thread.sleep(delay);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    static String utf8(byte[] bytes) {
        return new String(bytes, StandardCharsets.UTF_8);
    }

    @Override
    public void close() {
        server.stop(0);
    }
}
