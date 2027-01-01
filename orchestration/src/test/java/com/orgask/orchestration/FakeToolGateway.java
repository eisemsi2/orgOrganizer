package com.orgask.orchestration;

import com.orgask.orchestration.agents.ToolCallResult;
import com.orgask.orchestration.agents.ToolCredential;
import com.orgask.orchestration.agents.ToolGateway;
import com.orgask.orchestration.agents.ToolGatewayException;
import com.orgask.orchestration.agents.ToolServer;
import com.orgask.orchestration.agents.ToolSession;
import com.orgask.orchestration.agents.ToolSpec;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BiFunction;

/** Tool servers in memory for tests (ADR-0025): scripted tools and results; records every call and who made it. */
public final class FakeToolGateway implements ToolGateway {

    /** A call that reached a server: which one, with whose token, which tool and arguments. */
    public record Call(String server, String token, String tool, Map<String, Object> arguments) {}

    private final Map<String, List<ToolSpec>> tools = new LinkedHashMap<>();
    private final Map<String, BiFunction<String, Map<String, Object>, ToolCallResult>> results = new LinkedHashMap<>();
    private final Set<String> unreachable = new java.util.HashSet<>();
    private final Set<String> broken = new java.util.HashSet<>();
    private final List<Call> calls = new CopyOnWriteArrayList<>();
    private final List<ToolServer> servers = new CopyOnWriteArrayList<>();
    private final AtomicInteger open = new AtomicInteger();
    private final AtomicInteger opened = new AtomicInteger();

    public FakeToolGateway server(String name, List<ToolSpec> serverTools,
            BiFunction<String, Map<String, Object>, ToolCallResult> result) {
        tools.put(name, List.copyOf(serverTools));
        results.put(name, result);
        return this;
    }

    /** The server's session opens, then listing its tools fails with something other than ToolGatewayException. */
    public FakeToolGateway broken(String name) {
        broken.add(name);
        return this;
    }

    public FakeToolGateway unreachable(String name) {
        unreachable.add(name);
        return this;
    }

    @Override
    public ToolSession open(ToolServer server, ToolCredential credential, Duration requestTimeout) {
        if (unreachable.contains(server.name())) {
            throw new ToolGatewayException(ToolGatewayException.Kind.UNAVAILABLE, "unreachable");
        }
        servers.add(server);
        opened.incrementAndGet();
        open.incrementAndGet();
        return new ToolSession() {
            @Override
            public List<ToolSpec> tools() {
                if (broken.contains(server.name())) {
                    throw new IllegalStateException("malformed tool list");
                }
                return tools.getOrDefault(server.name(), List.of());
            }

            @Override
            public ToolCallResult call(String tool, Map<String, Object> arguments) {
                calls.add(new Call(server.name(), credential.reveal(), tool,
                        java.util.Collections.unmodifiableMap(new java.util.LinkedHashMap<>(arguments))));
                return results.get(server.name()).apply(tool, arguments);
            }

            @Override
            public void close() {
                open.decrementAndGet();
            }
        };
    }

    public List<Call> calls() {
        return calls;
    }

    /** Sessions opened and not yet closed. */
    public int openSessions() {
        return open.get();
    }

    /** The servers as they were opened, one per session. */
    public List<ToolServer> serversOpened() {
        return List.copyOf(servers);
    }

    public int sessionsOpened() {
        return opened.get();
    }

    public static ToolSpec tool(String name, String... properties) {
        Map<String, Object> props = new LinkedHashMap<>();
        for (String p : properties) {
            props.put(p, Map.of("type", "string"));
        }
        return new ToolSpec(name, "Does " + name, Map.of("type", "object", "properties", props));
    }

    public static ToolCallResult ok(String text) {
        return new ToolCallResult(ToolCallResult.Outcome.OK, text);
    }
}
