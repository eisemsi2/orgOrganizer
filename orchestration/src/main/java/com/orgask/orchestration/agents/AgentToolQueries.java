package com.orgask.orchestration.agents;

import com.orgask.core.SensitivityLabel;
import com.orgask.graph.OrgGraphQueries;
import com.orgask.llm.LlmException;
import com.orgask.llm.SecretResolver;
import java.net.URI;
import java.net.URISyntaxException;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * Which tool servers a position's agent may use now, and why not the others (ADR-0025 §1): only what the position's current holder (not a
 * delegate) switched on, on servers that take a user token, with that holder's own token. The agent and the setup check both ask here, so
 * that they can't disagree. Run inside a tenant transaction: RLS limits results to that tenant.
 */
public final class AgentToolQueries {

    /** Why an agent gets nothing from a server that somebody switched on for it. */
    public enum Problem {
        /** Whoever switched it on doesn't hold the position now. */
        HOLDER_CHANGED,
        /** The server or the grant is stored in a way that can't be used. */
        UNUSABLE,
        /** Nobody said where the holder's token is. */
        NO_TOKEN,
        TOKEN_EXPIRED,
        /** What is stored doesn't name a setting that is meant for tools, so it's never read. */
        REFERENCE_REFUSED,
        TOKEN_NOT_SET
    }

    /**
     * A server that somebody switched on for a position.
     *
     * @param by     who did
     * @param byName their name
     * @param token  the name of the setting with their token, if it's known and may be shown
     * @param access what the agent uses, or {@code problem} says why it gets nothing
     */
    public record Granted(UUID node, String position, String server, UUID by, String byName, Optional<String> token, Optional<ToolAccess> access, Optional<Problem> problem) {

        public Granted {
            Objects.requireNonNull(node, "node");
            Objects.requireNonNull(position, "position");
            Objects.requireNonNull(server, "server");
            Objects.requireNonNull(by, "by");
            Objects.requireNonNull(byName, "byName");
            Objects.requireNonNull(token, "token");
            if (access.isPresent() == problem.isPresent()) {
                throw new IllegalArgumentException("either the agent has access, or there is a problem");
            }
        }
    }

    private record Row(UUID node, String position, UUID server, String name, String endpoint, boolean takesUserTokens, List<String> tools, String label, UUID by, String byName,
            Optional<String> reference, boolean expired) {}

    private static final String ROWS = """
            select n.id as node, n.title, s.id as server, s.name, s.endpoint, s.auth_kind = 'user_token' and s.transport = 'streamable_http' as takes_user_tokens,
                   nt.allowed_tools, nt.label, u.id as granted_by, u.display_name, uc.secret_ref, coalesce(uc.expires_at <= now(), false) as expired
            from node_tools nt
            join nodes n on n.id = nt.node_id
            join mcp_servers s on s.id = nt.mcp_server_id
            join users u on u.id = nt.granted_by
            left join user_credentials uc on uc.mcp_server_id = s.id and uc.user_id = nt.granted_by
            """;

    private final OrgGraphQueries graph;
    private final SecretResolver secrets;

    /** @param secrets resolves the {@code env:NAME} references of holders' tokens */
    public AgentToolQueries(OrgGraphQueries graph, SecretResolver secrets) {
        this.graph = Objects.requireNonNull(graph, "graph");
        this.secrets = Objects.requireNonNull(secrets, "secrets");
    }

    /** Every server that was switched on for this position. */
    public List<Granted> of(JdbcClient tx, UUID node) {
        return tx.sql(ROWS + "where nt.node_id = ? order by s.name").param(node).query(AgentToolQueries::row).list().stream().map(row -> granted(tx, row)).toList();
    }

    /**
     * The same for all agents of the company's org. At level 0 a hybrid position's agent never drafts, so that one is left out. Those of
     * private graphs are too: whoever reads this may not know of them (FR-D2).
     */
    public List<Granted> ofOrg(JdbcClient tx) {
        return tx.sql(ROWS + """
                        join graphs g on g.id = n.graph_id
                        join node_bindings b on b.node_id = n.id
                        where n.status = 'active' and g.kind = 'canonical' and (b.kind = 'agent' or b.kind = 'hybrid' and b.autonomy_level >= 1)
                        order by n.title, n.id, s.name""").query(AgentToolQueries::row).list().stream().map(row -> granted(tx, row)).toList();
    }

    private Granted granted(JdbcClient tx, Row row) {
        if (graph.currentHolder(tx, row.node()).filter(row.by()::equals).isEmpty()) {
            return without(row, Problem.HOLDER_CHANGED);
        }
        if (!row.takesUserTokens()) {
            return without(row, Problem.UNUSABLE);
        }
        ToolServer server;
        ToolGrant grant;
        try {
            server = new ToolServer(row.server(), row.name(), new URI(row.endpoint()), headers(tx, row.server()));
            grant = new ToolGrant(row.server(), row.name(), Set.copyOf(row.tools()), scopes(tx, row.node(), row.server()), SensitivityLabel.fromDbValue(row.label()));
        } catch (URISyntaxException | IllegalArgumentException e) {   // not in the result: a malformed address may carry a secret
            return without(row, Problem.UNUSABLE);
        }
        if (row.reference().isEmpty()) {
            return without(row, Problem.NO_TOKEN);
        }
        if (row.expired()) {
            return without(row, Problem.TOKEN_EXPIRED);
        }
        Optional<String> name = name(row);
        if (name.isEmpty()) {   // a row may predate the rule or come from SQL
            return without(row, Problem.REFERENCE_REFUSED);
        }
        try {
            ToolCredential credential = new ToolCredential(secrets.resolve(row.reference().get()).reveal());
            return new Granted(row.node(), row.position(), row.name(), row.by(), row.byName(), name, Optional.of(new ToolAccess(server, grant, row.by(), credential)), Optional.empty());
        } catch (LlmException e) {
            return without(row, Problem.TOKEN_NOT_SET);
        }
    }

    private static Granted without(Row row, Problem problem) {
        return new Granted(row.node(), row.position(), row.name(), row.by(), row.byName(), name(row), Optional.empty(), Optional.of(problem));
    }

    private static Optional<String> name(Row row) {
        return row.reference().filter(ToolCredential::allowedReference).map(reference -> reference.substring("env:".length()));
    }

    private static Row row(ResultSet rs, int n) throws SQLException {
        return new Row(rs.getObject("node", UUID.class), rs.getString("title"), rs.getObject("server", UUID.class), rs.getString("name"), rs.getString("endpoint"),
                rs.getBoolean("takes_user_tokens"), List.of((String[]) rs.getArray("allowed_tools").getArray()), rs.getString("label"), rs.getObject("granted_by", UUID.class),
                rs.getString("display_name"), Optional.ofNullable(rs.getString("secret_ref")), rs.getBoolean("expired"));
    }

    /** {@code mcp_servers.config.headers}: extra request headers, never secrets (ADR-0025 §6). */
    private static Map<String, String> headers(JdbcClient tx, UUID server) {
        Map<String, String> headers = new LinkedHashMap<>();
        tx.sql("""
                        select h.key, h.value from mcp_servers s,
                             jsonb_each_text(case when jsonb_typeof(s.config -> 'headers') = 'object'
                                                  then s.config -> 'headers' else '{}'::jsonb end) h
                        where s.id = ?""")
                .param(server)
                .query((rs, n) -> headers.put(rs.getString("key"), rs.getString("value")))
                .list();
        if (headers.containsValue(null)) {
            throw new IllegalArgumentException("a header has no value");
        }
        return headers;
    }

    /** {@code node_tools.allowed_scopes}, a list of string maps (checked by {@code node_tool_scopes_valid}). */
    private static List<Map<String, String>> scopes(JdbcClient tx, UUID node, UUID server) {
        Map<Long, Map<String, String>> scopes = new TreeMap<>();
        tx.sql("""
                        select e.n, kv.key, kv.value
                        from node_tools nt, jsonb_array_elements(nt.allowed_scopes) with ordinality as e(scope, n),
                             jsonb_each_text(e.scope) kv
                        where nt.node_id = ? and nt.mcp_server_id = ?""")
                .params(node, server)
                .query((rs, n) -> scopes.computeIfAbsent(rs.getLong("n"), k -> new LinkedHashMap<>())
                        .put(rs.getString("key"), rs.getString("value")))
                .list();
        return List.copyOf(scopes.values());
    }
}
