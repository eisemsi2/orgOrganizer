package com.orgask.orchestration.models;

import static org.assertj.core.api.Assertions.assertThat;

import com.orgask.core.TenantId;
import com.orgask.core.Uuid7;
import com.orgask.persistence.TenantTransactions;
import com.orgask.testsupport.TestInfrastructure;
import java.util.Optional;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.simple.JdbcClient;

/** Provider configuration is read per tenant (ADR-0019 acceptance criterion 14). */
class LlmProviderQueriesIT {

    private static DataSource dataSource;
    private static TenantTransactions transactions;
    private final LlmProviderQueries queries = new LlmProviderQueries();

    @BeforeAll
    static void connect() {
        dataSource = TestInfrastructure.database().dataSource();
        transactions = new TenantTransactions(dataSource);
    }

    @Test
    void readsTheRouterProviderAndProvidersById() {
        TenantId tenant = tenant();
        UUID router = Uuid7.generate();
        UUID agents = Uuid7.generate();
        transactions.runInTenant(tenant, tx -> {
            insertProvider(tx, tenant, router, "meta", "https://api.meta.ai/v1", "muse-spark-1.3", "muse-ember-1.1");
            insertProvider(tx, tenant, agents, "local", "http://localhost:8000/v1", null, null);
        });

        Optional<ProviderConfig> found = transactions.inTenant(tenant, tx -> queries.routerProvider(tx));
        assertThat(found).hasValueSatisfying(p -> {
            assertThat(p.id()).isEqualTo(router);
            assertThat(p.apiStyle()).isEqualTo(ProviderConfig.OPENAI_COMPATIBLE);
            assertThat(p.baseUrl()).contains("https://api.meta.ai/v1");
            assertThat(p.secretRef()).isEqualTo("env:MODEL_API_KEY");
            assertThat(p.defaultModel()).contains("muse-spark-1.3");
            assertThat(p.routerModel()).contains("muse-ember-1.1");
        });
        Optional<ProviderConfig> byId = transactions.inTenant(tenant, tx -> queries.provider(tx, agents));
        assertThat(byId).hasValueSatisfying(p -> {
                    assertThat(p.name()).isEqualTo("local");
                    assertThat(p.defaultModel()).isEmpty();
                    assertThat(p.routerModel()).isEmpty();
                });
    }

    @Test
    void aTenantWithoutRouterModelHasNoRouterProvider() {
        TenantId tenant = tenant();
        transactions.runInTenant(tenant,
                tx -> insertProvider(tx, tenant, Uuid7.generate(), "meta", "https://api.meta.ai/v1", "muse-spark-1.3", null));

        Optional<ProviderConfig> found = transactions.inTenant(tenant, tx -> queries.routerProvider(tx));
        assertThat(found).isEmpty();
    }

    @Test
    void anotherTenantsProvidersAreInvisible() {
        TenantId acme = tenant();
        TenantId globex = tenant();
        UUID acmeProvider = Uuid7.generate();
        transactions.runInTenant(acme,
                tx -> insertProvider(tx, acme, acmeProvider, "meta", "https://api.meta.ai/v1", null, "muse-ember-1.1"));

        Optional<ProviderConfig> router = transactions.inTenant(globex, tx -> queries.routerProvider(tx));
        Optional<ProviderConfig> byId = transactions.inTenant(globex, tx -> queries.provider(tx, acmeProvider));
        assertThat(router).isEmpty();
        assertThat(byId).isEmpty();
    }

    private static TenantId tenant() {
        TenantId tenant = TenantId.generate();
        JdbcClient.create(dataSource).sql("insert into tenants (id, slug, name) values (?, ?, 'T')")
                .params(tenant.value(), "t-" + tenant.value().toString().substring(24)).update();
        return tenant;
    }

    private static void insertProvider(JdbcClient tx, TenantId tenant, UUID id, String name, String baseUrl,
            String defaultModel, String routerModel) {
        tx.sql("""
                        insert into llm_providers (id, tenant_id, name, api_style, base_url, secret_ref, default_model, router_model)
                        values (?, ?, ?, 'openai_compatible', ?, 'env:MODEL_API_KEY', ?, ?)""")
                .params(id, tenant.value(), name, baseUrl, defaultModel, routerModel)
                .update();
    }
}
