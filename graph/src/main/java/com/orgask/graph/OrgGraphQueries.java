package com.orgask.graph;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;

/** Queries over the org graph. Stateless; every method runs in the caller's transaction. */
public final class OrgGraphQueries {

    private static final String NODE_COLUMNS = "id, graph_id, parent_id, title, status";

    public Optional<GraphNode> node(JdbcClient tx, UUID nodeId) {
        return tx.sql("select " + NODE_COLUMNS + " from nodes where id = ?")
                .param(nodeId)
                .query(OrgGraphQueries::mapNode)
                .optional();
    }

    /** Active direct children, oldest first (a stable order for fan-out caps). */
    public List<GraphNode> activeChildren(JdbcClient tx, UUID nodeId) {
        return tx.sql("select " + NODE_COLUMNS + " from nodes where parent_id = ? and status = 'active' order by created_at, id")
                .param(nodeId)
                .query(OrgGraphQueries::mapNode)
                .list();
    }

    /** The active nodes the user holds right now, by title: where they can ask (FR-B1). */
    public List<GraphNode> heldNodes(JdbcClient tx, UUID userId) {
        return tx.sql("""
                        select n.id, n.graph_id, n.parent_id, n.title, n.status
                        from nodes n join node_assignments a on a.node_id = n.id
                        join users u on u.id = a.user_id and u.status = 'active'
                        where a.user_id = ? and a.kind = 'holder' and n.status = 'active'
                          and a.starts_at <= now() and (a.ends_at is null or a.ends_at > now())
                        order by n.title, n.id
                        """)
                .param(userId)
                .query(OrgGraphQueries::mapNode)
                .list();
    }

    /**
     * The user holding the node right now, if any. A deactivated person holds nothing, even if their assignment was
     * never ended: the node is vacant (#21, FR-A7).
     */
    public Optional<UUID> currentHolder(JdbcClient tx, UUID nodeId) {
        return tx.sql("""
                        select a.user_id from node_assignments a
                        join users u on u.id = a.user_id and u.status = 'active'
                        where a.node_id = ? and a.kind = 'holder'
                          and a.starts_at <= now() and (a.ends_at is null or a.ends_at > now())
                        """)
                .param(nodeId)
                .query(UUID.class)
                .optional();
    }

    /** The node's binding; nodes without one are bound to their human holder. */
    public NodeBinding binding(JdbcClient tx, UUID nodeId) {
        return tx.sql("""
                        select kind, autonomy_level, (extract(epoch from sla) * 1000)::bigint as sla_ms, llm_provider_id, model,
                               reasoning_effort
                        from node_bindings where node_id = ?
                        """)
                .param(nodeId)
                .query((rs, row) -> new NodeBinding(
                        BindingKind.fromDbValue(rs.getString("kind")),
                        rs.getInt("autonomy_level"),
                        Optional.ofNullable(rs.getObject("sla_ms", Long.class)).map(Duration::ofMillis),
                        Optional.ofNullable(rs.getObject("llm_provider_id", UUID.class)),
                        Optional.ofNullable(rs.getString("model")),
                        Optional.ofNullable(rs.getString("reasoning_effort"))))
                .optional()
                .orElseGet(NodeBinding::human);
    }

    /** The node's latest charter version. */
    public Optional<CharterVersion> charter(JdbcClient tx, UUID nodeId) {
        return tx.sql("select version, summary from charter_versions where node_id = ? order by version desc limit 1")
                .param(nodeId)
                .query((rs, row) -> new CharterVersion(rs.getInt("version"), rs.getString("summary")))
                .optional();
    }

    /** Summary of the node's latest charter version. */
    public Optional<String> charterSummary(JdbcClient tx, UUID nodeId) {
        return charter(tx, nodeId).map(CharterVersion::summary);
    }

    private static GraphNode mapNode(ResultSet rs, int row) throws SQLException {
        return new GraphNode(
                rs.getObject("id", UUID.class),
                rs.getObject("graph_id", UUID.class),
                rs.getObject("parent_id", UUID.class),
                rs.getString("title"),
                "active".equals(rs.getString("status")));
    }
}
