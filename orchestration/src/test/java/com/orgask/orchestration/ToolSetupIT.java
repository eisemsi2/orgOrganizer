package com.orgask.orchestration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.orgask.authz.AuthzSchema;
import com.orgask.authz.spicedb.SpiceDbClient;
import com.orgask.authz.sync.AuthzOutboxRelay;
import com.orgask.core.TenantId;
import com.orgask.core.UserId;
import com.orgask.core.Uuid7;
import com.orgask.persistence.TenantTransactions;
import com.orgask.testsupport.TestInfrastructure;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * ADR-0025 §6: setting up agent tools. Servers and credential references are for tenant admins; only a node's holder
 * switches its tools on; the holder and the managers above may see and switch them off. Anyone else gets "not found".
 *
 * <pre>
 *   ceo (maya)
 *   ├── vp_eng (priya)
 *   │   └── backend_bot (zoe, delegate: bob)
 *   └── vp_sales (sam)
 *   ada: tenant admin, holds nothing
 * </pre>
 */
class ToolSetupIT {

    private static SpiceDbClient spiceDb;
    private static DataSource dataSource;

    private TenantTransactions transactions;
    private TenantId tenant;
    private final Map<String, UUID> ids = new HashMap<>();
    private ToolSetupService setup;

    @BeforeAll
    static void connect() {
        dataSource = TestInfrastructure.database().dataSource();
        TestInfrastructure.SpiceDb endpoint = TestInfrastructure.spiceDb();
        spiceDb = SpiceDbClient.connect(endpoint.endpoint(), endpoint.presharedKey(), true, Duration.ofSeconds(10));
        spiceDb.ensureSchema(AuthzSchema.text());
    }

    @AfterAll
    static void disconnect() {
        if (spiceDb != null) {
            spiceDb.close();
        }
    }

    @BeforeEach
    void seed() {
        transactions = new TenantTransactions(dataSource);
        tenant = TenantId.generate();
        JdbcClient.create(dataSource).sql("insert into tenants (id, slug, name) values (?, ?, 'Acme')")
                .params(tenant.value(), "acme-" + tenant.value().toString().substring(24)).update();
        transactions.runInTenant(tenant, jdbc -> {
            for (String person : new String[] {"ada", "maya", "priya", "zoe", "bob", "sam"}) {
                jdbc.sql("insert into users (id, tenant_id, email, display_name, is_admin) values (?, ?, ?, ?, ?)")
                        .params(id(person), tenant.value(), person + "@acme.test", person, person.equals("ada"))
                        .update();
            }
            jdbc.sql("insert into graphs (id, tenant_id, kind, name) values (?, ?, 'canonical', 'Acme')")
                    .params(id("acme_org"), tenant.value()).update();
            node(jdbc, "ceo", null, "maya");
            node(jdbc, "vp_eng", "ceo", "priya");
            node(jdbc, "backend_bot", "vp_eng", "zoe");
            node(jdbc, "vp_sales", "ceo", "sam");
            jdbc.sql("""
                            insert into node_assignments (id, tenant_id, node_id, user_id, kind, starts_at, ends_at)
                            values (?, ?, ?, ?, 'delegate', now() - interval '1 day', now() + interval '7 days')""")
                    .params(Uuid7.generate(), tenant.value(), id("backend_bot"), id("bob")).update();
        });
        AuthzOutboxRelay relay = new AuthzOutboxRelay(transactions, spiceDb);
        while (relay.processPending(tenant, 1000).outboxRows() > 0) {
            // drain
        }
        setup = new ToolSetupService(transactions, spiceDb);
    }

    // ------------------------------------------------------------------ servers and credentials: tenant admins

    @Test
    void anAdminRegistersAServerAndBindsOneUsersTokenReference() {
        ToolServerView github = setup.registerServer(tenant, user("ada"), githubSettings());

        assertThat(github.name()).isEqualTo("GitHub");
        assertThat(github.endpoint()).isEqualTo("https://api.githubcopilot.com/mcp/");
        assertThat(github.headers()).containsEntry("X-MCP-Readonly", "true");
        assertThat(setup.servers(tenant, user("ada"))).containsExactly(github);

        setup.setCredential(tenant, user("ada"), github.id(), id("zoe"), "env:" + tokenName("ZOE"));
        assertThat(setup.servers(tenant, user("ada")).getFirst().credentials())
                .containsExactly(new ToolServerView.Credential(id("zoe"), "env:" + tokenName("ZOE")));

        setup.removeCredential(tenant, user("ada"), github.id(), id("zoe"));
        assertThat(setup.servers(tenant, user("ada")).getFirst().credentials()).isEmpty();
        assertThat(auditActions()).containsExactly("tool_server.registered", "tool_credential.set",
                "tool_credential.removed");
    }

    @Test
    void onlyAnAdminSetsUpServersAndCredentials() {
        ToolServerView github = setup.registerServer(tenant, user("ada"), githubSettings());

        for (String person : List.of("maya", "zoe")) {
            assertThatThrownBy(() -> setup.registerServer(tenant, user(person), githubSettings()))
                    .isInstanceOf(NotFoundException.class);
            assertThatThrownBy(() -> setup.servers(tenant, user(person))).isInstanceOf(NotFoundException.class);
            assertThatThrownBy(() -> setup.setCredential(tenant, user(person), github.id(), id(person),
                    "env:" + tokenName(person))).isInstanceOf(NotFoundException.class);
        }
    }

    @Test
    void aServerMustBeReachableSafelyAndCarryNoSecrets() {
        for (ToolServerSettings bad : List.of(
                new ToolServerSettings("GitHub", "http://mcp.example.com/", Map.of()),
                new ToolServerSettings("GitHub", "https://user:pass@mcp.example.com/", Map.of()),
                new ToolServerSettings("GitHub", "not a url", Map.of()),
                new ToolServerSettings("GitHub", "https://mcp.example.com/", Map.of("Authorization", "Bearer x")),
                new ToolServerSettings("GitHub", "https://mcp.example.com/", Map.of("X-Api-Key", "k")),
                new ToolServerSettings("GitHub", "https://mcp.example.com/", Map.of("X-Access-Token", "t")),
                new ToolServerSettings(" ", "https://mcp.example.com/", Map.of()))) {
            assertThatThrownBy(() -> setup.registerServer(tenant, user("ada"), bad)).as(bad.toString())
                    .isInstanceOf(IllegalArgumentException.class);
        }
        setup.registerServer(tenant, user("ada"), githubSettings());
        assertThatThrownBy(() -> setup.registerServer(tenant, user("ada"), githubSettings()))
                .isInstanceOf(ConflictException.class);
    }

    @Test
    void aCredentialIsAnEnvReferenceToOneUserOfThisTenant() {
        ToolServerView github = setup.registerServer(tenant, user("ada"), githubSettings());

        assertThatThrownBy(() -> setup.setCredential(tenant, user("ada"), github.id(), id("zoe"), "ghp_literal_token"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> setup.setCredential(tenant, user("ada"), github.id(), id("zoe"), "env:NO-DASHES"))
                .isInstanceOf(IllegalArgumentException.class);
        for (String serverSecret : List.of("env:DATABASE_PASSWORD", "env:MODEL_API_KEY", "env:ORGASK_DB_PASSWORD",
                "env:ORGASK_TOOL_")) {   // review finding: only variables set aside for tool tokens
            assertThatThrownBy(() -> setup.setCredential(tenant, user("ada"), github.id(), id("zoe"), serverSecret))
                    .as(serverSecret).isInstanceOf(IllegalArgumentException.class).hasMessageContaining("ORGASK_TOOL_");
        }
        assertThatThrownBy(() -> setup.setCredential(tenant, user("ada"), github.id(), UUID.randomUUID(),
                "env:" + tokenName("ZOE"))).isInstanceOf(NotFoundException.class);
        assertThatThrownBy(() -> setup.setCredential(tenant, user("ada"), UUID.randomUUID(), id("zoe"),
                "env:" + tokenName("ZOE"))).isInstanceOf(NotFoundException.class);

        setup.setCredential(tenant, user("ada"), github.id(), id("zoe"), "env:" + tokenName("ZOE"));
        assertThatThrownBy(() -> setup.setCredential(tenant, user("ada"), github.id(), id("sam"),
                "env:" + tokenName("ZOE"))).as("one token, one person").isInstanceOf(ConflictException.class);
    }

    // ------------------------------------------------------------------ grants: the holder only

    @Test
    void theHolderSwitchesToolsOnForTheirNode() {
        ToolServerView github = setup.registerServer(tenant, user("ada"), githubSettings());

        ToolGrantView grant = setup.grantTools(tenant, user("zoe"), id("backend_bot"), github.id(), paymentsGrant());

        assertThat(grant.serverName()).isEqualTo("GitHub");
        assertThat(grant.allowedTools()).containsExactlyInAnyOrder("list_issues", "get_file_contents");
        assertThat(grant.allowedScopes()).containsExactly(Map.of("owner", "acme", "repo", "payments-api"));
        assertThat(grant.label()).isEqualTo("confidential");
        assertThat(grant.grantedBy()).isEqualTo(id("zoe"));
        assertThat(grant.active()).as("granted by the current holder").isTrue();
        assertThat(grant.holderHasCredential()).as("zoe has no token bound yet").isFalse();
        assertThat(auditActions()).contains("node_tools.granted");
    }

    @Test
    void nobodyButTheHolderSwitchesToolsOn() {
        ToolServerView github = setup.registerServer(tenant, user("ada"), githubSettings());

        for (String person : List.of("priya", "maya", "bob", "ada", "sam")) {
            assertThatThrownBy(() -> setup.grantTools(tenant, user(person), id("backend_bot"), github.id(),
                    paymentsGrant())).as(person).isInstanceOf(NotFoundException.class);
        }
        assertThat(count("select count(*) from node_tools")).isZero();
    }

    @Test
    void aGrantNamesItsToolsScopesAndLabel() {
        ToolServerView github = setup.registerServer(tenant, user("ada"), githubSettings());

        for (ToolGrantSettings bad : List.of(
                new ToolGrantSettings(List.of(), List.of(), "confidential"),
                new ToolGrantSettings(List.of(" "), List.of(), "confidential"),
                new ToolGrantSettings(List.of("list_issues"), List.of(Map.of("owner", "acme"),
                        Map.of("owner", "acme", "repo", "x")), "confidential"),
                new ToolGrantSettings(List.of("list_issues"), List.of(Map.of()), "confidential"),
                new ToolGrantSettings(List.of("list_issues"), List.of(), "secret"),
                new ToolGrantSettings(List.of("list_issues"), List.of(), null))) {
            assertThatThrownBy(() -> setup.grantTools(tenant, user("zoe"), id("backend_bot"), github.id(), bad))
                    .as(bad.toString()).isInstanceOf(IllegalArgumentException.class);
        }
        assertThatThrownBy(() -> setup.grantTools(tenant, user("zoe"), id("backend_bot"), UUID.randomUUID(),
                paymentsGrant())).isInstanceOf(NotFoundException.class);
    }

    @Test
    void theHolderAndTheManagersAboveSeeTheSetupAndCanSwitchItOff() {
        ToolServerView github = setup.registerServer(tenant, user("ada"), githubSettings());
        setup.setCredential(tenant, user("ada"), github.id(), id("zoe"), "env:" + tokenName("ZOE"));
        setup.grantTools(tenant, user("zoe"), id("backend_bot"), github.id(), paymentsGrant());

        assertThat(setup.nodeTools(tenant, user("priya"), id("backend_bot"))).singleElement()
                .satisfies(grant -> assertThat(grant.holderHasCredential()).isTrue());
        assertThat(setup.nodeTools(tenant, user("zoe"), id("backend_bot"))).hasSize(1);
        assertThat(setup.nodeTools(tenant, user("zoe"), id("backend_bot")).toString())
                .as("never a secret reference").doesNotContain("env:");
        for (String person : List.of("sam", "ada")) {
            assertThatThrownBy(() -> setup.nodeTools(tenant, user(person), id("backend_bot")))
                    .isInstanceOf(NotFoundException.class);
            assertThatThrownBy(() -> setup.removeTools(tenant, user(person), id("backend_bot"), github.id()))
                    .isInstanceOf(NotFoundException.class);
        }

        setup.removeTools(tenant, user("priya"), id("backend_bot"), github.id());

        assertThat(setup.nodeTools(tenant, user("zoe"), id("backend_bot"))).isEmpty();
        assertThat(auditActions()).contains("node_tools.removed");
    }

    @Test
    void aNewHolderInheritsNoGrantUntilTheyMakeTheirOwn() {
        ToolServerView github = setup.registerServer(tenant, user("ada"), githubSettings());
        setup.grantTools(tenant, user("zoe"), id("backend_bot"), github.id(), paymentsGrant());
        transactions.runInTenant(tenant, jdbc -> {
            jdbc.sql("update node_assignments set ends_at = now() where node_id = ? and kind = 'holder'")
                    .param(id("backend_bot")).update();
            jdbc.sql("""
                            insert into node_assignments (id, tenant_id, node_id, user_id, kind, starts_at)
                            values (?, ?, ?, ?, 'holder', now())""")
                    .params(Uuid7.generate(), tenant.value(), id("backend_bot"), id("sam")).update();
        });

        assertThat(setup.nodeTools(tenant, user("priya"), id("backend_bot"))).singleElement()
                .satisfies(grant -> assertThat(grant.active()).as("zoe's grant does nothing for sam").isFalse());
    }

    // ------------------------------------------------------------------ helpers

    private static ToolServerSettings githubSettings() {
        return new ToolServerSettings("GitHub", "https://api.githubcopilot.com/mcp/",
                Map.of("X-MCP-Readonly", "true", "X-MCP-Toolsets", "repos,issues"));
    }

    private static ToolGrantSettings paymentsGrant() {
        return new ToolGrantSettings(List.of("list_issues", "get_file_contents"),
                List.of(Map.of("owner", "acme", "repo", "payments-api")), "confidential");
    }

    /** An env name unique to this test's tenant: a reference belongs to one user across tenants (V13). */
    private String tokenName(String person) {
        return "ORGASK_TOOL_" + person.toUpperCase(java.util.Locale.ROOT) + "_" + tenant.value().toString().replace("-", "").toUpperCase(
                java.util.Locale.ROOT);
    }

    private UUID id(String name) {
        return ids.computeIfAbsent(name, n -> Uuid7.generate());
    }

    private UserId user(String name) {
        return new UserId(id(name));
    }

    private void node(JdbcClient jdbc, String name, String parent, String holder) {
        jdbc.sql("insert into nodes (id, tenant_id, graph_id, parent_id, title) values (?, ?, ?, ?, ?)")
                .params(id(name), tenant.value(), id("acme_org"), parent == null ? null : id(parent), name).update();
        jdbc.sql("""
                        insert into node_assignments (id, tenant_id, node_id, user_id, kind, starts_at)
                        values (?, ?, ?, ?, 'holder', now() - interval '30 days')""")
                .params(Uuid7.generate(), tenant.value(), id(name), id(holder)).update();
    }

    private long count(String sql) {
        return transactions.inTenant(tenant, jdbc -> jdbc.sql(sql).query(Long.class).single());
    }

    private List<String> auditActions() {
        return transactions.inTenant(tenant, jdbc -> jdbc.sql("""
                        select action from audit_events
                        where action like 'tool%' or action like 'node_tools%' order by occurred_at""")
                .query(String.class).list());
    }
}
