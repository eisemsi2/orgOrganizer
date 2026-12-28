package com.orgask.graph;

import static org.assertj.core.api.Assertions.assertThat;

import com.orgask.core.TenantId;
import com.orgask.core.Uuid7;
import com.orgask.persistence.TenantTransactions;
import com.orgask.testsupport.TestInfrastructure;
import java.util.List;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.simple.JdbcClient;

/** The nodes a person can ask at from Slack (ADR-0020 AC6-8). */
class OrgGraphQueriesIT {

    private static DataSource dataSource;
    private static TenantTransactions transactions;
    private final OrgGraphQueries graph = new OrgGraphQueries();

    @BeforeAll
    static void connect() {
        dataSource = TestInfrastructure.database().dataSource();
        transactions = new TenantTransactions(dataSource);
    }

    @Test
    void heldNodesAreTheActiveNodesTheUserHoldsNowByTitle() {
        TenantId tenant = tenant();
        UUID maya = Uuid7.generate();
        UUID sam = Uuid7.generate();
        UUID graphId = Uuid7.generate();
        UUID ceo = Uuid7.generate();
        UUID product = Uuid7.generate();
        UUID sales = Uuid7.generate();
        UUID former = Uuid7.generate();
        UUID future = Uuid7.generate();
        UUID archived = Uuid7.generate();
        UUID delegated = Uuid7.generate();
        transactions.runInTenant(tenant, tx -> {
            user(tx, tenant, maya, "maya");
            user(tx, tenant, sam, "sam");
            tx.sql("insert into graphs (id, tenant_id, kind, name) values (?, ?, 'canonical', 'G')")
                    .params(graphId, tenant.value()).update();
            node(tx, tenant, graphId, ceo, null, "CEO", "active");
            node(tx, tenant, graphId, product, ceo, "Acting VP Product", "active");
            node(tx, tenant, graphId, sales, ceo, "VP Sales", "active");
            node(tx, tenant, graphId, former, ceo, "Former role", "active");
            node(tx, tenant, graphId, future, ceo, "Future role", "active");
            node(tx, tenant, graphId, archived, ceo, "Archived role", "archived");
            node(tx, tenant, graphId, delegated, ceo, "Delegated role", "active");
            assign(tx, tenant, ceo, maya, "holder", "now() - interval '1 day'", null);
            assign(tx, tenant, product, maya, "holder", "now() - interval '1 day'", null);
            assign(tx, tenant, sales, sam, "holder", "now() - interval '1 day'", null);
            assign(tx, tenant, former, maya, "holder", "now() - interval '10 days'", "now() - interval '1 day'");
            assign(tx, tenant, future, maya, "holder", "now() + interval '1 day'", null);
            assign(tx, tenant, archived, maya, "holder", "now() - interval '1 day'", null);
            assign(tx, tenant, delegated, maya, "delegate", "now() - interval '1 day'", "now() + interval '1 day'");
        });

        List<GraphNode> held = transactions.inTenant(tenant, tx -> graph.heldNodes(tx, maya));

        assertThat(held).extracting(GraphNode::title).containsExactly("Acting VP Product", "CEO");
        List<GraphNode> otherTenant = transactions.inTenant(tenant(), tx -> graph.heldNodes(tx, maya));
        assertThat(otherTenant).isEmpty();
    }

    @Test
    void aDeactivatedPersonHoldsNothingSoTheirNodeIsVacant() {   // #21, FR-A7
        TenantId tenant = tenant();
        UUID maya = Uuid7.generate();
        UUID sam = Uuid7.generate();
        UUID graphId = Uuid7.generate();
        UUID ceo = Uuid7.generate();
        UUID sales = Uuid7.generate();
        transactions.runInTenant(tenant, tx -> {
            user(tx, tenant, maya, "maya");
            user(tx, tenant, sam, "sam");
            tx.sql("insert into graphs (id, tenant_id, kind, name) values (?, ?, 'canonical', 'G')")
                    .params(graphId, tenant.value()).update();
            node(tx, tenant, graphId, ceo, null, "CEO", "active");
            node(tx, tenant, graphId, sales, ceo, "VP Sales", "active");
            assign(tx, tenant, ceo, maya, "holder", "now() - interval '1 day'", null);
            assign(tx, tenant, sales, sam, "holder", "now() - interval '1 day'", null);
            // Offboarded, but the assignment wasn't ended (nothing ends it automatically).
            tx.sql("update users set status = 'deactivated', deactivated_at = now() where id = ?").param(sam).update();
        });

        transactions.runInTenant(tenant, tx -> {
            assertThat(graph.currentHolder(tx, sales)).as("sam is deactivated: VP Sales is vacant").isEmpty();
            assertThat(graph.heldNodes(tx, sam)).isEmpty();
            assertThat(graph.currentHolder(tx, ceo)).contains(maya);
            assertThat(graph.heldNodes(tx, maya)).extracting(GraphNode::title).containsExactly("CEO");
        });
    }

    private static TenantId tenant() {
        TenantId tenant = TenantId.generate();
        JdbcClient.create(dataSource).sql("insert into tenants (id, slug, name) values (?, ?, 'T')")
                .params(tenant.value(), "t-" + tenant.value().toString().substring(24)).update();
        return tenant;
    }

    private static void user(JdbcClient tx, TenantId tenant, UUID id, String name) {
        tx.sql("insert into users (id, tenant_id, email, display_name) values (?, ?, ?, ?)")
                .params(id, tenant.value(), name + "@acme.test", name).update();
    }

    private static void node(JdbcClient tx, TenantId tenant, UUID graphId, UUID id, UUID parent, String title,
            String status) {
        tx.sql("""
                        insert into nodes (id, tenant_id, graph_id, parent_id, title, status, archived_at)
                        values (?, ?, ?, ?, ?, ?, case when ? = 'archived' then now() end)""")
                .params(id, tenant.value(), graphId, parent, title, status, status).update();
    }

    private static void assign(JdbcClient tx, TenantId tenant, UUID node, UUID user, String kind, String startsAt,
            String endsAt) {
        tx.sql("insert into node_assignments (id, tenant_id, node_id, user_id, kind, starts_at, ends_at) values (?, ?, ?, ?, ?, "
                        + startsAt + ", " + (endsAt == null ? "null" : endsAt) + ")")
                .params(Uuid7.generate(), tenant.value(), node, user, kind).update();
    }
}
