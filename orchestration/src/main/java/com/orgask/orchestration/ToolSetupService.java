package com.orgask.orchestration;

import com.orgask.authz.Authorizer;
import com.orgask.authz.Consistency;
import com.orgask.authz.ObjectRef;
import com.orgask.authz.SubjectRef;
import com.orgask.core.SensitivityLabel;
import com.orgask.core.TenantId;
import com.orgask.core.UserId;
import com.orgask.core.Uuid7;
import com.orgask.orchestration.agents.ToolGrant;
import com.orgask.orchestration.agents.ToolServer;
import com.orgask.persistence.TenantTransactions;
import java.net.URI;
import java.net.URISyntaxException;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * Sets up agent tools (ADR-0025 §6), until the graph editor does.
 *
 * <ul>
 *   <li>Servers and which user each token reference belongs to: tenant admins.</li>
 *   <li>Switching tools on at a node: its holder only ({@code grant_tools}), because the agent acts with the holder's
 *       own token.</li>
 *   <li>Seeing a node's tools and switching them off: its holder and the managers above ({@code configure}).</li>
 * </ul>
 *
 * Anyone else gets "not found". Every change writes an audit event; none holds a secret, only {@code env:NAME}
 * references, and the references are shown to admins only.
 */
public final class ToolSetupService {

    /** Header names that look like they carry a secret: those belong in a token reference, not in config. */
    private static final Pattern SECRET_HEADER = Pattern.compile(
            "(?i).*(auth|token|secret|key|cookie|password|session|credential).*");

    private final TenantTransactions transactions;
    private final Authorizer authorizer;

    public ToolSetupService(TenantTransactions transactions, Authorizer authorizer) {
        this.transactions = Objects.requireNonNull(transactions);
        this.authorizer = Objects.requireNonNull(authorizer);
    }

    // ------------------------------------------------------------------ servers and credentials: tenant admins

    public ToolServerView registerServer(TenantId tenant, UserId user, ToolServerSettings settings) {
        TenantSettingsService.requireAdmin(authorizer, tenant, user);
        if (settings == null || settings.name() == null || settings.name().isBlank()) {
            throw new IllegalArgumentException("name is required");
        }
        Map<String, String> headers = settings.headers() == null ? Map.of() : Map.copyOf(settings.headers());
        for (String header : headers.keySet()) {
            if (SECRET_HEADER.matcher(header).matches()) {
                throw new IllegalArgumentException("header '" + header
                        + "' looks like it carries a secret: tokens go in a credential reference, never in config");
            }
        }
        UUID id = Uuid7.generate();
        String name = settings.name().strip();
        // Checks the endpoint (https, or http on loopback; no credentials in it) and the reserved headers.
        ToolServer server = new ToolServer(id, name, endpoint(settings.endpoint()), headers);
        return transactions.inTenant(tenant, tx -> {
            if (tx.sql("select count(*) from mcp_servers where name = ?").param(name).query(Long.class).single() > 0) {
                throw new ConflictException("a tool server named '" + name + "' exists");
            }
            tx.sql("""
                            insert into mcp_servers (id, tenant_id, name, transport, endpoint, auth_kind, config)
                            values (?, ?, ?, 'streamable_http', ?, 'user_token', ?::jsonb)""")
                    .params(id, tenant.value(), name, server.endpoint().toString(),
                            "{\"headers\":" + Json.object(headers) + "}")
                    .update();
            audit(tx, tenant, user, "tool_server.registered", "mcp_server", id, Map.of("name", name));
            return server(tx, id);
        });
    }

    public List<ToolServerView> servers(TenantId tenant, UserId user) {
        TenantSettingsService.requireAdmin(authorizer, tenant, user);
        return transactions.inTenant(tenant, tx -> tx.sql("select id from mcp_servers order by name")
                .query(UUID.class).list().stream().map(id -> server(tx, id)).toList());
    }

    /** Binds a token reference to one user of this tenant; a reference belongs to one user only, across tenants. */
    public void setCredential(TenantId tenant, UserId user, UUID serverId, UUID userId, String secretRef) {
        TenantSettingsService.requireAdmin(authorizer, tenant, user);
        if (!com.orgask.orchestration.agents.ToolCredential.allowedReference(secretRef)) {
            throw new IllegalArgumentException("secretRef must be " + com.orgask.orchestration.agents.ToolCredential
                    .REFERENCE_PREFIX + "NAME, naming an environment variable set aside for tool tokens");
        }
        try {
            transactions.runInTenant(tenant, tx -> {
                requireServer(tx, serverId);
                if (tx.sql("select count(*) from users where id = ? and status = 'active'").param(userId)
                        .query(Long.class).single() == 0) {
                    throw new NotFoundException("no user " + userId);
                }
                tx.sql("""
                                insert into user_credentials (tenant_id, user_id, mcp_server_id, secret_ref)
                                values (?, ?, ?, ?)
                                on conflict (user_id, mcp_server_id) do update set secret_ref = excluded.secret_ref""")
                        .params(tenant.value(), userId, serverId, secretRef)
                        .update();
                audit(tx, tenant, user, "tool_credential.set", "mcp_server", serverId,
                        Map.of("userId", userId.toString()));
            });
        } catch (DataIntegrityViolationException e) {
            if (sqlState(e).equals("23P01")) {
                throw new ConflictException("that reference already belongs to someone else");
            }
            throw e;
        }
    }

    public void removeCredential(TenantId tenant, UserId user, UUID serverId, UUID userId) {
        TenantSettingsService.requireAdmin(authorizer, tenant, user);
        transactions.runInTenant(tenant, tx -> {
            requireServer(tx, serverId);
            if (tx.sql("delete from user_credentials where mcp_server_id = ? and user_id = ?")
                    .params(serverId, userId).update() > 0) {
                audit(tx, tenant, user, "tool_credential.removed", "mcp_server", serverId,
                        Map.of("userId", userId.toString()));
            }
        });
    }

    // ------------------------------------------------------------------ node tools

    /** The holder switches tools on (or changes them); the grant is theirs, made with their token in mind. */
    public ToolGrantView grantTools(TenantId tenant, UserId user, UUID nodeId, UUID serverId, ToolGrantSettings settings) {
        requireNode(tenant, user, nodeId, "grant_tools");
        if (settings == null || settings.allowedTools() == null) {
            throw new IllegalArgumentException("allowedTools is required");
        }
        SensitivityLabel label = label(settings.label());
        List<Map<String, String>> scopes = settings.allowedScopes() == null ? List.of() : settings.allowedScopes();
        if (scopes.stream().anyMatch(Objects::isNull)) {
            throw new IllegalArgumentException("a scope can't be null");
        }
        return transactions.inTenant(tenant, tx -> {
            String serverName = requireServer(tx, serverId);
            // Checks the tools (at least one, none blank) and the scopes (non-empty, all naming the same arguments).
            ToolGrant grant = new ToolGrant(serverId, serverName, new LinkedHashSet<>(settings.allowedTools()), scopes,
                    label);
            tx.sql("""
                            insert into node_tools (tenant_id, node_id, mcp_server_id, allowed_tools, allowed_scopes,
                                                    label, granted_by, granted_at)
                            values (?, ?, ?, ?::text[], ?::jsonb, ?, ?, now())
                            on conflict (node_id, mcp_server_id) do update
                                set allowed_tools = excluded.allowed_tools, allowed_scopes = excluded.allowed_scopes,
                                    label = excluded.label, granted_by = excluded.granted_by, granted_at = now()""")
                    .params(tenant.value(), nodeId, serverId, textArray(grant.allowedTools().stream().sorted().toList()),
                            Json.objects(grant.scopes()), label.dbValue(), user.value())
                    .update();
            audit(tx, tenant, user, "node_tools.granted", "node", nodeId, Map.of("serverId", serverId.toString(),
                    "tools", String.join(",", grant.allowedTools().stream().sorted().toList()),
                    "scopes", Integer.toString(grant.scopes().size()), "label", label.dbValue()));
            return grants(tx, nodeId).stream().filter(g -> g.serverId().equals(serverId)).findFirst().orElseThrow();
        });
    }

    /** The holder or a manager above switches a server's tools off. */
    public void removeTools(TenantId tenant, UserId user, UUID nodeId, UUID serverId) {
        requireNode(tenant, user, nodeId, "configure");
        transactions.runInTenant(tenant, tx -> {
            if (tx.sql("delete from node_tools where node_id = ? and mcp_server_id = ?").params(nodeId, serverId)
                    .update() > 0) {
                audit(tx, tenant, user, "node_tools.removed", "node", nodeId, Map.of("serverId", serverId.toString()));
            }
        });
    }

    public List<ToolGrantView> nodeTools(TenantId tenant, UserId user, UUID nodeId) {
        requireNode(tenant, user, nodeId, "configure");
        return transactions.inTenant(tenant, tx -> grants(tx, nodeId));
    }

    // ------------------------------------------------------------------ reads

    private static ToolServerView server(JdbcClient tx, UUID id) {
        Map<String, String> headers = new TreeMap<>();
        tx.sql("""
                        select h.key, h.value from mcp_servers s,
                             jsonb_each_text(case when jsonb_typeof(s.config -> 'headers') = 'object'
                                                  then s.config -> 'headers' else '{}'::jsonb end) h
                        where s.id = ?""")
                .param(id)
                .query((rs, n) -> headers.put(rs.getString("key"), rs.getString("value")))
                .list();
        List<ToolServerView.Credential> credentials = tx.sql("""
                        select user_id, secret_ref from user_credentials where mcp_server_id = ? order by user_id""")
                .param(id)
                .query((rs, n) -> new ToolServerView.Credential(rs.getObject("user_id", UUID.class),
                        rs.getString("secret_ref")))
                .list();
        return tx.sql("select name, endpoint from mcp_servers where id = ?").param(id)
                .query((rs, n) -> new ToolServerView(id, rs.getString("name"), rs.getString("endpoint"),
                        Map.copyOf(headers), credentials))
                .single();
    }

    private static List<ToolGrantView> grants(JdbcClient tx, UUID nodeId) {
        record Row(UUID serverId, String name, List<String> tools, String label, UUID grantedBy, java.time.Instant at,
                boolean active, boolean credential) {}
        List<Row> rows = tx.sql("""
                        select nt.mcp_server_id, s.name, nt.allowed_tools, nt.label, nt.granted_by, nt.granted_at,
                               nt.granted_by = (select a.user_id from node_assignments a
                                                join users u on u.id = a.user_id and u.status = 'active'
                                                where a.node_id = nt.node_id and a.kind = 'holder'
                                                  and a.starts_at <= now() and (a.ends_at is null or a.ends_at > now()))
                                   as active,
                               exists (select 1 from user_credentials uc
                                       where uc.user_id = nt.granted_by and uc.mcp_server_id = nt.mcp_server_id
                                         and (uc.expires_at is null or uc.expires_at > now())) as credential
                        from node_tools nt join mcp_servers s on s.id = nt.mcp_server_id
                        where nt.node_id = ? order by s.name""")
                .param(nodeId)
                .query((rs, n) -> new Row(rs.getObject("mcp_server_id", UUID.class), rs.getString("name"),
                        List.of((String[]) rs.getArray("allowed_tools").getArray()), rs.getString("label"),
                        rs.getObject("granted_by", UUID.class), rs.getTimestamp("granted_at").toInstant(),
                        rs.getBoolean("active"), rs.getBoolean("credential")))
                .list();
        List<ToolGrantView> views = new ArrayList<>();
        for (Row row : rows) {
            views.add(new ToolGrantView(row.serverId(), row.name(), new LinkedHashSet<>(row.tools()),
                    scopes(tx, nodeId, row.serverId()), row.label(), row.grantedBy(), row.at(), row.active(),
                    row.credential()));
        }
        return views;
    }

    private static List<Map<String, String>> scopes(JdbcClient tx, UUID nodeId, UUID serverId) {
        Map<Long, Map<String, String>> scopes = new TreeMap<>();
        tx.sql("""
                        select e.n, kv.key, kv.value
                        from node_tools nt, jsonb_array_elements(nt.allowed_scopes) with ordinality as e(scope, n),
                             jsonb_each_text(e.scope) kv
                        where nt.node_id = ? and nt.mcp_server_id = ?""")
                .params(nodeId, serverId)
                .query((rs, n) -> scopes.computeIfAbsent(rs.getLong("n"), k -> new LinkedHashMap<>())
                        .put(rs.getString("key"), rs.getString("value")))
                .list();
        return scopes.values().stream().map(Map::copyOf).toList();
    }

    // ------------------------------------------------------------------ access and input

    /** The node exists in this tenant and the caller has {@code permission} on it; else "not found". */
    private void requireNode(TenantId tenant, UserId user, UUID nodeId, String permission) {
        boolean allowed = authorizer.check(ObjectRef.of("node", nodeId), permission, SubjectRef.user(user.value()),
                Consistency.fullyConsistent())
                && transactions.inTenant(tenant, tx -> tx.sql("select count(*) from nodes where id = ?")
                        .param(nodeId).query(Long.class).single() == 1);
        if (!allowed) {
            throw new NotFoundException("no node " + nodeId + " you can set tools up for");
        }
    }

    /** The server's name; "not found" unless it is this tenant's and takes each holder's own token. */
    private static String requireServer(JdbcClient tx, UUID serverId) {
        return tx.sql("select name from mcp_servers where id = ? and auth_kind = 'user_token'")
                .param(serverId).query(String.class).optional()
                .orElseThrow(() -> new NotFoundException("no tool server " + serverId));
    }

    /** Parses an endpoint without echoing it: a malformed URL may carry credentials. */
    private static URI endpoint(String text) {
        if (text == null) {
            throw new IllegalArgumentException("endpoint is required");
        }
        try {
            return new URI(text.strip());
        } catch (URISyntaxException e) {
            throw new IllegalArgumentException("the endpoint is not a valid URL");
        }
    }

    private static SensitivityLabel label(String value) {
        if (value == null) {
            throw new IllegalArgumentException("label is required: public, internal, confidential or restricted");
        }
        try {
            return SensitivityLabel.fromDbValue(value);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("unknown label '" + value
                    + "'; one of public, internal, confidential, restricted");
        }
    }

    /** A Postgres text[] literal, every element quoted. */
    private static String textArray(List<String> values) {
        StringBuilder out = new StringBuilder("{");
        for (int i = 0; i < values.size(); i++) {
            if (i > 0) {
                out.append(',');
            }
            out.append('"').append(values.get(i).replace("\\", "\\\\").replace("\"", "\\\"")).append('"');
        }
        return out.append('}').toString();
    }

    private static String sqlState(Throwable e) {
        for (Throwable t = e; t != null; t = t.getCause()) {
            if (t instanceof SQLException sql && sql.getSQLState() != null) {
                return sql.getSQLState();
            }
        }
        return "";
    }

    private static void audit(JdbcClient tx, TenantId tenant, UserId user, String action, String objectType,
            UUID objectId, Map<String, String> details) {
        tx.sql("""
                        insert into audit_events (tenant_id, actor_kind, actor_user_id, action, object_type, object_id, details)
                        values (?, 'user', ?, ?, ?, ?, ?::jsonb)""")
                .params(tenant.value(), user.value(), action, objectType, objectId, Json.object(details))
                .update();
    }
}
