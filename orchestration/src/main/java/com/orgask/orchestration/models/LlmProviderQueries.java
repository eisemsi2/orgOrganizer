package com.orgask.orchestration.models;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Optional;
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
