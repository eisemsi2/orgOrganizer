package com.orgask.channel.slack;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.orgask.core.TenantId;
import com.orgask.core.UserId;
import com.orgask.core.Uuid7;
import com.orgask.persistence.TenantTransactions;
import com.orgask.testsupport.TestInfrastructure;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.simple.JdbcClient;

/** ADR-0020 AC4-5: linking Slack members to OrgAsk users by email. */
class SlackIdentitiesIT {

    /** A workspace per test: Slack member ids are unique per workspace across all tenants, like in production. */
    private final String workspace = "T" + UUID.randomUUID().toString().substring(0, 8).toUpperCase(java.util.Locale.ROOT);
    private static DataSource dataSource;
    private static TenantTransactions transactions;

    private final FakeSlackApi slack = new FakeSlackApi();
    private SlackIdentities identities;
    private TenantId tenant;
    private UUID maya;

    @BeforeAll
    static void connect() {
        dataSource = TestInfrastructure.database().dataSource();
        transactions = new TenantTransactions(dataSource);
    }

    @BeforeEach
    void setUp() {
        identities = new SlackIdentities(transactions, slack, workspace);
        tenant = tenant();
        maya = user(tenant, "Maya@Acme.test");
    }

    // ------------------------------------------------------------------ AC4: linking on first contact

    @Test
    void aFullMemberIsLinkedByEmailOnFirstContactAndByTheLinkAfterwards() {
        slack.member(member("U1", "maya@acme.test"));

        assertThat(identities.user(tenant, "U1")).contains(new UserId(maya));
        assertThat(links()).containsExactly(List.of(maya.toString(), "slack", workspace, "U1"));

        slack.calls.clear();
        assertThat(identities.user(tenant, "U1")).contains(new UserId(maya));
        assertThat(slack.calls).isEmpty();
    }

    @Test
    void anOrgAskUserIsFoundInSlackByEmailForNotificationsAndLinked() {
        slack.member(member("U1", "MAYA@acme.test"));

        assertThat(identities.slackUser(tenant, new UserId(maya))).contains("U1");
        assertThat(links()).hasSize(1);

        slack.calls.clear();
        assertThat(identities.slackUser(tenant, new UserId(maya))).contains("U1");
        assertThat(slack.calls).isEmpty();
    }

    // ------------------------------------------------------------------ AC5: who is not set up

    @Test
    void guestsBotsDeletedMembersAndMembersWithoutEmailAreNotLinked() {
        slack.member(new SlackUser("U2", workspace, Optional.of("maya@acme.test"), false, false, true));
        slack.member(new SlackUser("U3", workspace, Optional.of("maya@acme.test"), true, false, false));
        slack.member(new SlackUser("U4", workspace, Optional.of("maya@acme.test"), false, true, false));
        slack.member(new SlackUser("U5", workspace, Optional.empty(), false, false, false));

        for (String id : List.of("U2", "U3", "U4", "U5", "U404")) {
            assertThat(identities.user(tenant, id)).as(id).isEmpty();
        }
        assertThat(links()).isEmpty();
    }

    @Test
    void aMemberOfAnotherWorkspaceIsNotLinked() {
        slack.member(new SlackUser("U6", "T0OTHER", Optional.of("maya@acme.test"), false, false, false));

        assertThat(identities.user(tenant, "U6")).isEmpty();
        assertThat(identities.slackUser(tenant, new UserId(maya))).isEmpty();
        assertThat(links()).isEmpty();
    }

    @Test
    void anEmailThatMatchesNoActiveUserIsNotLinked() {
        UUID sam = user(tenant, "sam@acme.test");
        deactivate(sam);
        slack.member(member("U7", "nobody@acme.test")).member(member("U8", "sam@acme.test"));

        assertThat(identities.user(tenant, "U7")).isEmpty();
        assertThat(identities.user(tenant, "U8")).isEmpty();
        assertThat(identities.slackUser(tenant, new UserId(sam))).isEmpty();
        assertThat(links()).isEmpty();
    }

    @Test
    void aLinkedUserWhoIsDeactivatedLaterNoLongerActs() {
        slack.member(member("U1", "maya@acme.test"));
        assertThat(identities.user(tenant, "U1")).isPresent();

        deactivate(maya);

        assertThat(identities.user(tenant, "U1")).isEmpty();
        assertThat(identities.slackUser(tenant, new UserId(maya))).isEmpty();
    }

    // ------------------------------------------------------------------ #86: a new address in the org file, as if it were a new person

    @Test
    void aLinkMovesToTheActiveUserWithTheAddressWhenItsOwnerHasLeft() {
        slack.member(member("U1", "maya@acme.test"));
        identities.user(tenant, "U1");
        UUID mayaNow = user(tenant, "maya.new@acme.test");
        deactivate(maya);
        slack.member(member("U1", "Maya.New@acme.test"));

        assertThat(identities.slackUser(tenant, new UserId(mayaNow))).as("when she is asked").contains("U1");

        assertThat(links()).containsExactly(List.of(mayaNow.toString(), "slack", workspace, "U1"));
        assertThat(moves()).containsExactly("{\"to\": \"%s\", \"from\": \"%s\"}".formatted(mayaNow, maya));
        assertThat(identities.user(tenant, "U1")).contains(new UserId(mayaNow));
        assertThat(moves()).as("once").hasSize(1);
    }

    @Test
    void onlyThisOneLinkMoves() {
        link("slack", workspace, "U1");
        link("slack", workspace, "U2");
        link("slack", workspace + "-OTHER", "U1");
        link("teams", workspace, "U1");
        UUID mayaNow = user(tenant, "maya.new@acme.test");
        deactivate(maya);
        slack.member(member("U1", "maya.new@acme.test"));

        assertThat(identities.slackUser(tenant, new UserId(mayaNow))).contains("U1");

        assertThat(links()).filteredOn(link -> link.getFirst().equals(mayaNow.toString())).containsExactly(List.of(mayaNow.toString(), "slack", workspace, "U1"));
        assertThat(links()).filteredOn(link -> link.getFirst().equals(maya.toString())).hasSize(3);
    }

    private void link(String provider, String workspace, String account) {
        transactions.runInTenant(tenant, tx -> tx.sql(
                        "insert into chat_identities (id, tenant_id, user_id, provider, workspace_id, external_user_id) values (?, ?, ?, ?, ?, ?)")
                .params(Uuid7.generate(), tenant.value(), maya, provider, workspace, account).update());
    }

    @Test
    void itAlsoMovesWhenSheAsksFirst() {
        slack.member(member("U1", "maya@acme.test"));
        identities.user(tenant, "U1");
        UUID mayaNow = user(tenant, "maya.new@acme.test");
        deactivate(maya);
        slack.member(member("U1", "maya.new@acme.test"));

        assertThat(identities.user(tenant, "U1")).contains(new UserId(mayaNow));
        assertThat(moves()).hasSize(1);
    }

    @Test
    void aGuestDoesNotGetALinkThatSomebodyLeftBehind() {
        slack.member(member("U1", "maya@acme.test"));
        identities.user(tenant, "U1");
        user(tenant, "maya.new@acme.test");
        deactivate(maya);
        slack.member(new SlackUser("U1", workspace, Optional.of("maya.new@acme.test"), false, false, true));

        assertThat(identities.user(tenant, "U1")).isEmpty();
        assertThat(moves()).isEmpty();
    }

    /** An org file brings her old entry back while a message goes out to the new one. */
    @Test
    void aLinkDoesNotMoveWhileItsOwnerComesBack() throws Exception {
        slack.member(member("U1", "maya@acme.test"));
        identities.user(tenant, "U1");
        UUID mayaNow = user(tenant, "maya.new@acme.test");
        deactivate(maya);
        slack.member(member("U1", "maya.new@acme.test"));
        CountDownLatch back = new CountDownLatch(1);
        CountDownLatch waiting = new CountDownLatch(1);
        try (ExecutorService threads = Executors.newFixedThreadPool(2)) {
            Future<?> file = threads.submit(() -> transactions.runInTenant(tenant, tx -> {
                tx.sql("update users set status = 'active', deactivated_at = null where id = ?").param(maya).update();
                back.countDown();
                await(waiting);
            }));
            await(back);
            Future<Optional<String>> message = threads.submit(() -> identities.slackUser(tenant, new UserId(mayaNow)));
            assertThatThrownBy(() -> message.get(1, TimeUnit.SECONDS)).as("it waits for the file").isInstanceOf(TimeoutException.class);
            waiting.countDown();
            file.get(10, TimeUnit.SECONDS);

            assertThat(message.get(10, TimeUnit.SECONDS)).isEmpty();
        } finally {
            waiting.countDown();
        }
        assertThat(links()).containsExactly(List.of(maya.toString(), "slack", workspace, "U1"));
        assertThat(moves()).isEmpty();
    }

    private static void await(CountDownLatch latch) {
        try {
            assertThat(latch.await(10, TimeUnit.SECONDS)).isTrue();
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
    }

    @Test
    void aLinkOfSomebodyActiveDoesNotMove() {
        slack.member(member("U1", "maya@acme.test"));
        identities.user(tenant, "U1");
        UUID other = user(tenant, "other@acme.test");
        slack.member(member("U1", "other@acme.test"));

        assertThat(identities.slackUser(tenant, new UserId(other))).isEmpty();
        assertThat(identities.user(tenant, "U1")).contains(new UserId(maya));
        assertThat(moves()).isEmpty();
    }

    @Test
    void aLinkOfAnotherCompanyDoesNotMove() {
        slack.member(member("U1", "maya@acme.test"));
        identities.user(tenant, "U1");
        deactivate(maya);
        TenantId globex = tenant();
        UUID there = user(globex, "maya@acme.test");

        assertThat(identities.slackUser(globex, new UserId(there))).isEmpty();
        assertThat(identities.user(globex, "U1")).isEmpty();
        assertThat(links()).containsExactly(List.of(maya.toString(), "slack", workspace, "U1"));
    }

    private List<String> moves() {
        return transactions.inTenant(tenant, tx -> tx.sql("select details::text from audit_events where action = 'chat_identity.moved' and actor_kind = 'system' order by id")
                .query(String.class).list());
    }

    @Test
    void anotherTenantsUserWithTheSameEmailIsNeverLinked() {
        TenantId globex = tenant();
        slack.member(member("U1", "maya@acme.test"));

        assertThat(identities.user(globex, "U1")).isEmpty();
        assertThat(identities.user(tenant, "U1")).contains(new UserId(maya));
    }

    // ------------------------------------------------------------------ helpers

    private SlackUser member(String id, String email) {
        return new SlackUser(id, workspace, Optional.of(email), false, false, false);
    }

    private List<List<String>> links() {
        return transactions.inTenant(tenant, tx -> tx.sql("""
                        select user_id::text, provider, workspace_id, external_user_id from chat_identities
                        order by external_user_id""")
                .query((rs, row) -> List.of(rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4)))
                .list());
    }

    private void deactivate(UUID user) {
        transactions.runInTenant(tenant, tx -> tx.sql(
                "update users set status = 'deactivated', deactivated_at = now() where id = ?").param(user).update());
    }

    private static TenantId tenant() {
        TenantId tenant = TenantId.generate();
        JdbcClient.create(dataSource).sql("insert into tenants (id, slug, name) values (?, ?, 'T')")
                .params(tenant.value(), "t-" + tenant.value().toString().substring(24)).update();
        return tenant;
    }

    private static UUID user(TenantId tenant, String email) {
        UUID id = Uuid7.generate();
        new TenantTransactions(dataSource).runInTenant(tenant, tx -> tx.sql(
                        "insert into users (id, tenant_id, email, display_name) values (?, ?, ?, ?)")
                .params(id, tenant.value(), email, email).update());
        return id;
    }
}
