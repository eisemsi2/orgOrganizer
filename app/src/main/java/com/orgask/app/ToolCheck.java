package com.orgask.app;

import com.orgask.graph.OrgGraphQueries;
import com.orgask.llm.EnvSecretResolver;
import com.orgask.orchestration.agents.AgentToolQueries;
import com.orgask.orchestration.agents.AgentToolQueries.Granted;
import com.orgask.orchestration.agents.AgentToolQueries.Problem;
import com.orgask.orchestration.agents.ToolAccess;
import com.orgask.orchestration.agents.ToolGatewayException;
import com.orgask.orchestration.agents.ToolPolicy;
import com.orgask.orchestration.agents.ToolSession;
import com.orgask.orchestration.agents.ToolSpec;
import com.orgask.persistence.TenantTransactions;
import java.net.URI;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.stream.Collectors;

/**
 * Connects to every tool server as the agents do, with the token of the position's holder, and lists its tools. It calls none (ADR-0038, 9).
 * Nothing that a server says is printed.
 */
final class ToolCheck {

    static final String TOOLS = "Tools";
    private static final String GUIDE = " (docs/try-it/agent-tools.md)";
    private static final String NEW_TOKEN = "put it into .env, then run docker compose up -d";

    /** What is the same for several positions is said once: one server, one person, and what's wrong between them. */
    private record Same(String server, UUID person, Optional<Problem> problem) {}

    private final TenantTransactions transactions;
    private final CheckCommand.Outside outside;
    private final Consumer<Finding> tell;
    private boolean wrong;

    ToolCheck(TenantTransactions transactions, CheckCommand.Outside outside, Consumer<Finding> tell) {
        this.transactions = transactions;
        this.outside = outside;
        this.tell = tell;
    }

    /** @param several whether the company has to be named */
    void run(InstallationCheck.Company company, boolean several) {
        String of = InstallationCheck.of(company, several);
        AgentToolQueries tools = new AgentToolQueries(new OrgGraphQueries(), new EnvSecretResolver(outside.environment()));
        List<Granted> granted = transactions.inTenant(company.id(), tools::ofOrg);
        granted.stream().collect(Collectors.groupingBy(one -> new Same(one.server(), one.by(), one.problem()), LinkedHashMap::new, Collectors.toList()))
                .forEach((same, all) -> same.problem().ifPresentOrElse(problem -> tell(without(of, all, problem)), () -> connect(of, all)));
        List<Granted> usable = granted.stream().filter(one -> one.access().isPresent()).toList();
        if (!wrong && !usable.isEmpty()) {
            List<String> servers = usable.stream().map(Granted::server).distinct().sorted().toList();
            long positions = usable.stream().map(Granted::node).distinct().count();
            tell(Finding.ok(TOOLS, of + InstallationCheck.list(servers) + (servers.size() == 1 ? " has" : " have") + " every tool that "
                    + (positions == 1 ? "1 position" : positions + " positions") + " may use"));
        }
    }

    private void tell(Finding finding) {
        wrong |= finding.kind() == Finding.Kind.WRONG;
        tell.accept(finding);
    }

    private static Finding without(String of, List<Granted> all, Problem problem) {
        Granted one = all.getFirst();
        String cannot = of + positions(all) + " can't use " + one.server();
        String person = one.byName();
        return switch (problem) {
            case HOLDER_CHANGED -> Finding.note(TOOLS, cannot + " any more: " + person + " allowed it, but isn't the holder now",
                    "whoever holds it now allows it again, with a token of their own" + GUIDE);
            case UNUSABLE -> Finding.wrong(TOOLS, cannot + ": it's registered in a way that OrgAsk can't use", "an admin registers it again under another name" + GUIDE);
            case NO_TOKEN -> Finding.wrong(TOOLS, cannot + ": OrgAsk has no token of " + person, "an admin says which setting it's in" + GUIDE);
            case TOKEN_EXPIRED -> Finding.wrong(TOOLS, cannot + ": " + person + "'s token has expired", "an admin removes it and names a new one" + GUIDE);
            case REFERENCE_REFUSED -> Finding.wrong(TOOLS, cannot + ": the name of " + person + "'s token has to begin with ORGASK_TOOL_", "an admin names it again" + GUIDE);
            case TOKEN_NOT_SET -> Finding.wrong(TOOLS, cannot + ": " + person + "'s token is missing, " + one.token().orElseThrow() + " isn't set", NEW_TOKEN);
        };
    }

    /** @param all the same server and the same token */
    private void connect(String of, List<Granted> all) {
        Granted one = all.getFirst();
        ToolAccess access = one.access().orElseThrow();
        List<ToolSpec> tools;
        try (ToolSession session = outside.tools().open(access.server(), access.credential(), ToolPolicy.CALL_TIMEOUT)) {
            tools = session.tools();
        } catch (RuntimeException e) {   // the agent leaves out the server then, whatever it was
            String cannot = of + positions(all) + " can't use " + one.server() + ": ";
            tell(e instanceof ToolGatewayException refused && refused.kind() == ToolGatewayException.Kind.AUTH
                    ? Finding.wrong(TOOLS, cannot + "it refuses " + one.byName() + "'s token in " + one.token().orElseThrow(), "get a new one from " + one.byName() + ", " + NEW_TOKEN)
                    : Finding.wrong(TOOLS, cannot + "nothing at " + host(access.server().endpoint()) + " answers like a tool server",
                            "is the address right and complete (many end in /mcp), is the server running, and may this machine reach it?" + localhost(access.server().endpoint())));
            return;
        }
        Set<String> there = tools.stream().map(ToolSpec::name).collect(Collectors.toSet());
        for (Granted position : all) {
            ToolPolicy policy = new ToolPolicy(position.access().orElseThrow().grant());
            Set<String> offered = policy.offered(tools).stream().map(ToolSpec::name).collect(Collectors.toSet());
            for (String tool : new TreeSet<>(policy.grant().allowedTools())) {
                if (!there.contains(tool)) {
                    tell(Finding.wrong(TOOLS, of + position.position() + " can't use " + tool + ": it isn't among " + one.server() + "'s tools",
                            "is the name right? " + one.byName() + " chooses the tools" + GUIDE));
                } else if (!offered.contains(tool)) {
                    String limits = InstallationCheck.list(policy.grant().scopedArguments().stream().sorted().toList());
                    tell(Finding.wrong(TOOLS, of + position.position() + " can't use " + tool + ": OrgAsk can't limit it to " + limits,
                            one.byName() + " chooses a tool that asks for " + limits + " instead" + GUIDE));
                }
            }
        }
    }

    private static String positions(List<Granted> all) {
        return InstallationCheck.list(all.stream().map(Granted::position).toList());
    }

    private static String host(URI address) {
        return address.getHost() + (address.getPort() < 0 ? "" : ":" + address.getPort());
    }

    private static String localhost(URI address) {
        return address.getScheme().equals("http") ? " In Docker, localhost is OrgAsk's own container, so the server needs an https address" : "";   // http is for localhost only
    }
}
