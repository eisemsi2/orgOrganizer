package com.orgask.authz.sync;

import static org.assertj.core.api.Assertions.assertThat;

import com.orgask.authz.AuthzSchema;
import com.orgask.authz.Consistency;
import com.orgask.authz.ObjectRef;
import com.orgask.authz.Relationship;
import com.orgask.authz.SubjectRef;
import com.orgask.authz.ZedToken;
import com.orgask.authz.spicedb.SpiceDbClient;
import com.orgask.core.TenantId;
import com.orgask.core.Uuid7;
import com.orgask.persistence.TenantTransactions;
import com.orgask.testsupport.TestInfrastructure;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * End to end: Postgres changes -> outbox triggers -> relay -> SpiceDB -> permission checks.
 * Covers sequences the static zed validation files can't express (reorgs, archival, revocation).
 */
class AuthzSyncIT {

    private static SpiceDbClient spiceDb;
    private static TenantTransactions transactions;
    private static AuthzOutboxRelay relay;

    private Org org;

    @BeforeAll
    static void connect() {
        DataSource dataSource = TestInfrastructure.database().dataSource();
        TestInfrastructure.SpiceDb endpoint = TestInfrastructure.spiceDb();
        spiceDb = SpiceDbClient.connect(endpoint.endpoint(), endpoint.presharedKey(), true, Duration.ofSeconds(10));
        spiceDb.ensureSchema(AuthzSchema.text());
        transactions = new TenantTransactions(dataSource);
        relay = new AuthzOutboxRelay(transactions, spiceDb);
    }

    @AfterAll
    static void disconnect() {
        if (spiceDb != null) {
            spiceDb.close();
        }
    }

    @BeforeEach
    void seedOrg() {
        org = Org.seed(TestInfrastructure.database().dataSource());
    }

    @Test
    void hierarchyIsSyncedToSpiceDb() {
        ZedToken token = sync();

        assertThat(can("node", "backend_lead", "manage", "maya", token)).isTrue();
        assertThat(can("node", "backend_lead", "manage", "priya", token)).isTrue();
        assertThat(can("node", "backend_lead", "manage", "sam", token)).isFalse();
        assertThat(can("node", "p_carol_insights", "manage", "alice", token)).isTrue();
        assertThat(can("node", "p_carol_insights", "view_structure", "priya", token)).isFalse();
        assertThat(spiceDb.lookupResources("node", "manage", user("priya"), Consistency.atLeastAsFresh(token)))
                .contains(org.id("vp_eng").toString(), org.id("backend_lead").toString())
                .doesNotContain(org.id("vp_sales").toString(), org.id("p_root").toString());
    }

    @Test
    void reorgMovesAuthorityToTheNewManager() {
        sync();
        org.run(jdbc -> jdbc.sql("update nodes set parent_id = ? where id = ?")
                .params(org.id("vp_sales"), org.id("backend_lead")).update());
        ZedToken token = sync();

        assertThat(can("node", "backend_lead", "manage", "sam", token)).isTrue();
        assertThat(can("node", "backend_lead", "manage", "alice", token)).isFalse();
        assertThat(can("node", "backend_lead", "manage", "priya", token)).isFalse();
        assertThat(can("node", "backend_lead", "manage", "maya", token)).isTrue();
    }

    @Test
    void archivalTurnsTheOwnerIntoAnExpiringReader() {
        sync();
        org.run(jdbc -> {
            jdbc.sql("update node_assignments set ends_at = now() where node_id = ? and user_id = ? and kind = 'holder'")
                    .params(org.id("eng_mgr_1"), org.id("alice")).update();
            jdbc.sql("insert into node_assignments (id, tenant_id, node_id, user_id, kind) values (?, ?, ?, ?, 'holder')")
                    .params(Uuid7.generate(), org.tenant.value(), org.id("eng_mgr_1"), org.id("zoe")).update();
        });
        ZedToken token = sync();

        assertThat(can("node", "p_carol_insights", "manage", "alice", token)).isFalse();
        assertThat(can("node", "p_carol_insights", "view_content", "alice", token)).isTrue();
        assertThat(can("node", "p_carol_insights", "view_structure", "zoe", token)).isFalse();
        assertThat(can("node", "eng_mgr_1", "manage", "zoe", token)).isTrue();

        Relationship member = spiceDb.read(ObjectRef.of("graph", org.id("alice_team"))).stream()
                .filter(r -> r.relation().equals("member"))
                .findFirst()
                .orElseThrow();
        assertThat(member.subject()).isEqualTo(user("alice"));
        assertThat(member.expiresAt()).isBetween(Instant.now().plus(Duration.ofDays(29)), Instant.now().plus(Duration.ofDays(31)));
    }

    @Test
    void removingAConsultLinkRevokesAccess() {
        org.run(jdbc -> jdbc.sql("""
                        insert into consult_links (tenant_id, graph_id, target_node_id, source_node_id)
                        values (?, ?, ?, ?)""")
                .params(org.tenant.value(), org.id("acme_org"), org.id("vp_sales"), org.id("eng_mgr_1")).update());
        ZedToken granted = sync();
        assertThat(can("node", "vp_sales", "ask", "alice", granted)).isTrue();

        org.run(jdbc -> jdbc.sql("delete from consult_links where target_node_id = ?").param(org.id("vp_sales")).update());
        ZedToken revoked = sync();
        assertThat(can("node", "vp_sales", "ask", "alice", revoked)).isFalse();
    }

    @Test
    void reprocessingAnUnchangedObjectWritesNothing() {
        sync();
        org.run(jdbc -> jdbc.sql("insert into authz_outbox (tenant_id, object_type, object_id) values (?, 'node', ?)")
                .params(org.tenant.value(), org.id("backend_lead")).update());

        AuthzOutboxRelay.Result result = relay.processPending(org.tenant, 100);
        assertThat(result.outboxRows()).isEqualTo(1);
        assertThat(result.touched()).isZero();
        assertThat(result.deleted()).isZero();
        assertThat(result.zedToken()).isEmpty();
    }

    @Test
    void comparingFindsWhatSpiceDbDoesNotKnowAndChangesNothing() {
        OrgPermissions permissions = new OrgPermissions(transactions, spiceDb);
        assertThat(permissions.compare(org.tenant)).as("nothing is there yet").isEqualTo(OrgPermissions.Comparison.ON_ITS_WAY);
        assertThat(spiceDb.read(ObjectRef.of("node", org.id("ceo")))).isEmpty();

        org.run(jdbc -> jdbc.sql("""
                        insert into node_assignments (id, tenant_id, node_id, user_id, kind, starts_at, ends_at)
                        values (?, ?, ?, ?, 'delegate', now() - interval '1 hour', now() + interval '3 days 1 second 123456 microseconds')""")
                .params(Uuid7.generate(), org.tenant.value(), org.id("vp_sales"), org.id("zoe")).update());
        sync();
        assertThat(permissions.compare(org.tenant)).isEqualTo(OrgPermissions.Comparison.SAME);

        spiceDb.write(List.of(new Relationship(ObjectRef.of("node", org.id("vp_sales")), "holder", user("zoe"), null)), List.of());
        assertThat(permissions.compare(org.tenant)).as("more than the database says is as wrong as less").isEqualTo(OrgPermissions.Comparison.DIFFERENT);

        org.run(jdbc -> jdbc.sql("insert into authz_outbox (tenant_id, object_type, object_id, not_before) values (?, 'node', ?, now() + interval '1 day')")
                .params(org.tenant.value(), org.id("vp_sales")).update());
        assertThat(permissions.compare(org.tenant)).as("what is sent tomorrow doesn't help today").isEqualTo(OrgPermissions.Comparison.DIFFERENT);
    }

    /** What the setup check names if SpiceDB has lost something, for example after a restore. */
    @Test
    void everythingCanBeSentAgain() throws IOException {
        sync();
        JdbcClient admin = JdbcClient.create(TestInfrastructure.asSuperuser(TestInfrastructure.database()).dataSource());
        List<String> types = admin.sql("select distinct resource_type from authz_relationships where tenant_id = ?").param(org.tenant.value()).query(String.class).list();
        for (String type : types) {
            for (UUID id : admin.sql("select distinct resource_id from authz_relationships where tenant_id = ? and resource_type = ?").params(org.tenant.value(), type).query(UUID.class).list()) {
                spiceDb.write(List.of(), spiceDb.read(ObjectRef.of(type, id)));
            }
        }
        OrgPermissions permissions = new OrgPermissions(transactions, spiceDb);
        assertThat(permissions.compare(org.tenant)).isEqualTo(OrgPermissions.Comparison.DIFFERENT);

        admin.sql(refill()).update();

        assertThat(permissions.compare(org.tenant)).isEqualTo(OrgPermissions.Comparison.ON_ITS_WAY);
        sync();
        assertThat(permissions.compare(org.tenant)).isEqualTo(OrgPermissions.Comparison.SAME);
        assertThat(types).as("the table's own list").isSubsetOf(admin.sql("select distinct object_type from authz_outbox where tenant_id = ?").param(org.tenant.value()).query(String.class).list());
        assertThat(admin.sql("select pg_get_constraintdef(oid) from pg_constraint where conname = 'authz_outbox_object_type_check'").query(String.class).single())
                .as("every type that OrgAsk sends").satisfies(check -> assertThat(Pattern.compile("'(\\w+)'").matcher(check).results().map(found -> found.group(1)))
                        .allSatisfy(type -> assertThat(refill()).contains("'" + type + "'")));
    }

    private static String refill() throws IOException {
        return Files.readString(Path.of("../deploy/refill-permissions.sql"));
    }

    @Test
    void saysWhatIsWrongWithSpiceDb() {
        assertThat(spiceDb.state(AuthzSchema.text())).isEqualTo(SpiceDbClient.State.READY);
        assertThat(spiceDb.state(AuthzSchema.text() + "\n\ndefinition newer {}")).isEqualTo(SpiceDbClient.State.OTHER_SCHEMA);
        assertThat(state(TestInfrastructure.spiceDb().endpoint(), "a-wrong-key")).isEqualTo(SpiceDbClient.State.KEY_REFUSED);
        assertThat(state("localhost:1", "any")).isEqualTo(SpiceDbClient.State.UNREACHABLE);
    }

    private static SpiceDbClient.State state(String endpoint, String key) {
        try (SpiceDbClient client = SpiceDbClient.connect(endpoint, key, true, Duration.ofSeconds(5))) {
            return client.state(AuthzSchema.text());
        }
    }

    @Test
    void comparingStaysInOneCompany() {
        sync();
        Org other = Org.seed(TestInfrastructure.database().dataSource());

        assertThat(new OrgPermissions(transactions, spiceDb).compare(org.tenant)).isEqualTo(OrgPermissions.Comparison.SAME);
        assertThat(new OrgPermissions(transactions, spiceDb).compare(other.tenant)).isEqualTo(OrgPermissions.Comparison.ON_ITS_WAY);
    }

    // ---- helpers -------------------------------------------------------------------------------

    /** Runs the relay until the tenant's outbox is drained; returns the last written revision. */
    private ZedToken sync() {
        Optional<ZedToken> last = Optional.empty();
        AuthzOutboxRelay.Result result;
        do {
            result = relay.processPending(org.tenant, 200);
            if (result.zedToken().isPresent()) {
                last = result.zedToken();
            }
        } while (result.outboxRows() > 0);
        return last.orElseThrow(() -> new AssertionError("sync wrote nothing"));
    }

    private boolean can(String type, String object, String permission, String person, ZedToken token) {
        return spiceDb.check(ObjectRef.of(type, org.id(object)), permission, user(person), Consistency.atLeastAsFresh(token));
    }

    private SubjectRef user(String person) {
        return SubjectRef.user(org.id(person));
    }

    /**
     * Fresh tenant per test (random ids, so tests never collide in the shared database and SpiceDB):
     * <pre>
     *   ceo (maya) ── vp_eng (priya) ── eng_mgr_1 (alice) ── backend_lead (carol)
     *            └── vp_sales (sam)
     *   private graph alice_team (owner alice, anchor eng_mgr_1): p_root ── p_carol_insights
     * </pre>
     */
    private record Org(TenantId tenant, Map<String, UUID> ids, TenantTransactions transactions) {

        UUID id(String name) {
            return ids.computeIfAbsent(name, n -> Uuid7.generate());
        }

        void run(java.util.function.Consumer<JdbcClient> work) {
            transactions.runInTenant(tenant, work);
        }

        static Org seed(DataSource dataSource) {
            TenantId tenant = TenantId.generate();
            Org org = new Org(tenant, new HashMap<>(), new TenantTransactions(dataSource));
            JdbcClient.create(dataSource).sql("insert into tenants (id, slug, name) values (?, ?, 'Acme')")
                    .params(tenant.value(), "acme-" + tenant.value().toString().substring(24)).update();
            org.run(jdbc -> {
                for (String person : new String[] {"maya", "priya", "alice", "carol", "sam", "zoe"}) {
                    jdbc.sql("insert into users (id, tenant_id, email, display_name) values (?, ?, ?, ?)")
                            .params(org.id(person), tenant.value(), person + "@acme.test", person).update();
                }
                jdbc.sql("insert into graphs (id, tenant_id, kind, name) values (?, ?, 'canonical', 'Acme')")
                        .params(org.id("acme_org"), tenant.value()).update();
                org.node(jdbc, "acme_org", "ceo", null, "maya");
                org.node(jdbc, "acme_org", "vp_eng", "ceo", "priya");
                org.node(jdbc, "acme_org", "vp_sales", "ceo", "sam");
                org.node(jdbc, "acme_org", "eng_mgr_1", "vp_eng", "alice");
                org.node(jdbc, "acme_org", "backend_lead", "eng_mgr_1", "carol");
                jdbc.sql("""
                                insert into graphs (id, tenant_id, kind, name, owner_user_id, anchor_node_id)
                                values (?, ?, 'private', 'Alice team', ?, ?)""")
                        .params(org.id("alice_team"), tenant.value(), org.id("alice"), org.id("eng_mgr_1")).update();
                org.node(jdbc, "alice_team", "p_root", null, null);
                org.node(jdbc, "alice_team", "p_carol_insights", "p_root", null);
            });
            return org;
        }

        private void node(JdbcClient jdbc, String graph, String name, String parent, String holder) {
            jdbc.sql("insert into nodes (id, tenant_id, graph_id, parent_id, title) values (?, ?, ?, ?, ?)")
                    .params(id(name), tenant.value(), id(graph), parent == null ? null : id(parent), name).update();
            if (holder != null) {
                jdbc.sql("""
                                insert into node_assignments (id, tenant_id, node_id, user_id, kind, starts_at)
                                values (?, ?, ?, ?, 'holder', now() - interval '30 days')""")
                        .params(Uuid7.generate(), tenant.value(), id(name), id(holder)).update();
            }
        }
    }
}
