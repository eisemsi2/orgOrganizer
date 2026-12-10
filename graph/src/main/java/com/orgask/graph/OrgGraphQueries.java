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

    /** The user holding the node right now, if any. */
    public Optional<UUID> currentHolder(JdbcClient tx, UUID nodeId) {
        return tx.sql("""
                        select user_id from node_assignments
                        where node_id = ? and kind = 'holder'
                          and starts_at <= now() and (ends_at is null or ends_at > now())
                        """)
                .param(nodeId)
                .query(UUID.class)
                .optional();
    }

    /** The node's binding; nodes without one are bound to their human holder. */
    public NodeBinding binding(JdbcClient tx, UUID nodeId) {
        return tx.sql("""
                        select kind, autonomy_level, (extract(epoch from sla) * 1000)::bigint as sla_ms, llm_provider_id, model
                        from node_bindings where node_id = ?
                        """)
                .param(nodeId)
                .query((rs, row) -> new NodeBinding(
                        BindingKind.fromDbValue(rs.getString("kind")),
                        rs.getInt("autonomy_level"),
                        Optional.ofNullable(rs.getObject("sla_ms", Long.class)).map(Duration::ofMillis),
                        Optional.ofNullable(rs.getObject("llm_provider_id", UUID.class)),
                        Optional.ofNullable(rs.getString("model"))))
                .optional()
                .orElseGet(NodeBinding::human);
    }

    /** Summary of the node's latest charter version. */
    public Optional<String> charterSummary(JdbcClient tx, UUID nodeId) {
        return tx.sql("select summary from charter_versions where node_id = ? order by version desc limit 1")
                .param(nodeId)
                .query(String.class)
                .optional();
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
