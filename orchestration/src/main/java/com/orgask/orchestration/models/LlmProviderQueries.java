package com.orgask.orchestration.models;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;

/** Reads the tenant's LLM providers. Run inside a tenant transaction: RLS limits results to that tenant. */
public final class LlmProviderQueries {

    private static final String COLUMNS = "id, name, api_style, base_url, secret_ref, default_model, router_model";

    /** The provider whose {@code router_model} is set, if the tenant has one (at most one, migration V9). */
    public Optional<ProviderConfig> routerProvider(JdbcClient tx) {
        return tx.sql("select " + COLUMNS + " from llm_providers where router_model is not null")
                .query(LlmProviderQueries::map)
                .optional();
    }

    public Optional<ProviderConfig> provider(JdbcClient tx, UUID providerId) {
        return tx.sql("select " + COLUMNS + " from llm_providers where id = ?")
                .param(providerId)
                .query(LlmProviderQueries::map)
                .optional();
    }

    /**
     * Every model that a question to the company's org could need: for routing, for agents, and for single positions. Routing comes first.
     * Those of private graphs are left out, because whoever reads this may not know that there is one (FR-D2).
     */
    public Map<ProviderConfig, Set<String>> modelsInUse(JdbcClient tx) {
        Map<ProviderConfig, Set<String>> used = new LinkedHashMap<>();
        for (ProviderConfig provider : tx.sql("select " + COLUMNS + " from llm_providers order by router_model is null, created_at, id").query(LlmProviderQueries::map).list()) {
            Set<String> models = new LinkedHashSet<>();
            provider.routerModel().ifPresent(models::add);
            provider.defaultModel().ifPresent(models::add);
            models.addAll(tx.sql("""
                            select distinct b.model from node_bindings b join nodes n on n.id = b.node_id join graphs g on g.id = n.graph_id
                            where b.llm_provider_id = ? and b.kind in ('agent', 'hybrid') and b.model is not null and n.status = 'active' and g.kind = 'canonical'
                            order by b.model""").param(provider.id()).query(String.class).list());
            if (!models.isEmpty()) {
                used.put(provider, models);
            }
        }
        return used;
    }

    private static ProviderConfig map(ResultSet rs, int row) throws SQLException {
        return new ProviderConfig(
                rs.getObject("id", UUID.class),
                rs.getString("name"),
                rs.getString("api_style"),
                Optional.ofNullable(rs.getString("base_url")),
                rs.getString("secret_ref"),
                Optional.ofNullable(rs.getString("default_model")),
                Optional.ofNullable(rs.getString("router_model")));
    }
}
