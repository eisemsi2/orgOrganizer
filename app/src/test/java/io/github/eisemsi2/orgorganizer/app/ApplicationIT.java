package io.github.eisemsi2.orgorganizer.app;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.eisemsi2.orgorganizer.authz.Authorizer;
import io.github.eisemsi2.orgorganizer.authz.Consistency;
import io.github.eisemsi2.orgorganizer.authz.ObjectRef;
import io.github.eisemsi2.orgorganizer.authz.SchemaManager;
import io.github.eisemsi2.orgorganizer.authz.SubjectRef;
import io.github.eisemsi2.orgorganizer.core.TenantId;
import io.github.eisemsi2.orgorganizer.core.Uuid7;
import io.github.eisemsi2.orgorganizer.persistence.TenantTransactions;
import io.github.eisemsi2.orgorganizer.testsupport.TestInfrastructure;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/** Boots the whole application against real Postgres and SpiceDB. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class ApplicationIT {

    @BeforeAll
    static void requireInfrastructure() {
        // Skips the class (or fails in CI) before the Spring context starts if there is no infrastructure.
        TestInfrastructure.database();
        TestInfrastructure.spiceDb();
    }

    @DynamicPropertySource
    static void infrastructure(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> TestInfrastructure.database().jdbcUrl());
        registry.add("spring.datasource.username", () -> TestInfrastructure.database().username());
        registry.add("spring.datasource.password", () -> TestInfrastructure.database().password());
        registry.add("orgorganizer.spicedb.endpoint", () -> TestInfrastructure.spiceDb().endpoint());
        registry.add("orgorganizer.spicedb.preshared-key", () -> TestInfrastructure.spiceDb().presharedKey());
        registry.add("orgorganizer.spicedb.plaintext", () -> "true");
        registry.add("orgorganizer.authz.relay.interval", () -> "200ms");
    }

    @Autowired
    Environment environment;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    TenantTransactions transactions;

    @Autowired
    Authorizer authorizer;

    @Autowired
    SchemaManager schemaManager;

    @Test
    void healthEndpointIsUp() throws Exception {
        String port = environment.getRequiredProperty("local.server.port");
        HttpResponse<String> response = HttpClient.newHttpClient().send(
                HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/actuator/health")).build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.body()).contains("\"status\":\"UP\"");
    }

    @Test
    void migrationsAndSchemaAreApplied() {
        long migrations = jdbc.sql("select count(*) from flyway_schema_history where success").query(Long.class).single();
        assertThat(migrations).isGreaterThanOrEqualTo(7);
        assertThat(schemaManager.readSchema()).contains("definition node").contains("accept_from_ancestor");
    }

    @Test
    void scheduledRelaySyncsNewDataToSpiceDb() throws InterruptedException {
        TenantId tenant = TenantId.generate();
        UUID ceo = Uuid7.generate();
        UUID node = Uuid7.generate();
        UUID maya = Uuid7.generate();
        UUID graph = Uuid7.generate();
        jdbc.sql("insert into tenants (id, slug, name) values (?, ?, 'App test')")
                .params(tenant.value(), "app-" + tenant.value().toString().substring(24)).update();
        transactions.runInTenant(tenant, tx -> {
            tx.sql("insert into users (id, tenant_id, email, display_name) values (?, ?, 'maya@app.test', 'Maya')")
                    .params(maya, tenant.value()).update();
            tx.sql("insert into graphs (id, tenant_id, kind, name) values (?, ?, 'canonical', 'Org')")
                    .params(graph, tenant.value()).update();
            tx.sql("insert into nodes (id, tenant_id, graph_id, title) values (?, ?, ?, 'CEO')")
                    .params(ceo, tenant.value(), graph).update();
            tx.sql("insert into nodes (id, tenant_id, graph_id, parent_id, title) values (?, ?, ?, ?, 'VP')")
                    .params(node, tenant.value(), graph, ceo).update();
            tx.sql("insert into node_assignments (id, tenant_id, node_id, user_id, kind) values (?, ?, ?, ?, 'holder')")
                    .params(Uuid7.generate(), tenant.value(), ceo, maya).update();
        });

        Instant deadline = Instant.now().plus(Duration.ofSeconds(15));
        boolean synced = false;
        while (!synced && Instant.now().isBefore(deadline)) {
            synced = authorizer.check(ObjectRef.of("node", node), "manage", SubjectRef.user(maya),
                    Consistency.fullyConsistent());
            if (!synced) {
                Thread.sleep(100);
            }
        }
        assertThat(synced).as("relay synced the new hierarchy to SpiceDB within 15s").isTrue();
    }
}
