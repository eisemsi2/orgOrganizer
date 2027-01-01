package com.orgask.channel.slack;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.orgask.channel.slack.SlackPeople.Problem;
import com.orgask.channel.slack.SlackPeople.Unreachable;
import com.orgask.core.UserId;
import com.orgask.core.Uuid7;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;

/** Who would never hear about a question (ADR-0038). */
class SlackPeopleIT {

    private final SlackFixture org = new SlackFixture();
    private final FakeSlackApi slack = new FakeSlackApi();
    private final List<String> pauses = new ArrayList<>();
    private final SlackPeople people = new SlackPeople(SlackFixture.TRANSACTIONS, slack, org.workspace, () -> pauses.add("pause"));

    @Test
    void whoeverHoldsAPositionHasToBeAFullMember() {
        org.holdNodes("Design");
        assertThat(people.look(org.tenant)).isEqualTo(new SlackPeople.Result(1, List.of(
                new Unreachable("Carol", "carol@acme.test", List.of("Design", "Frontend lead"), Problem.NOBODY, Optional.empty()))));

        slack.member(new SlackUser("U1", org.workspace, Optional.of("carol@acme.test"), false, false, true));
        assertThat(problems()).as("a guest").containsExactly(Problem.NOT_A_FULL_MEMBER);
        slack.member(new SlackUser("U1", "T-OTHER", Optional.of("carol@acme.test"), false, false, false));
        assertThat(problems()).containsExactly(Problem.OTHER_WORKSPACE);
        slack.member(new SlackUser("U1", org.workspace, Optional.of("Carol@acme.test"), false, false, false));
        assertThat(people.look(org.tenant)).isEqualTo(new SlackPeople.Result(1, List.of()));
    }

    @Test
    void itPostsNothingAndLinksNobody() {
        org.holdNode();
        slack.member(new SlackUser("U1", org.workspace, Optional.of("carol@acme.test"), false, false, false));

        people.look(org.tenant);

        assertThat(slack.calls).containsExactly("users.lookupByEmail carol@acme.test");
        assertThat(links()).isZero();
    }

    @Test
    void whoeverIsLinkedAlreadyIsFoundByTheLink() {
        org.holdNode();
        link("U9", org.user);
        slack.member(new SlackUser("U9", org.workspace, Optional.of("carol.new@acme.test"), false, false, false));
        assertThat(problems()).as("the address may have changed since").isEmpty();
        assertThat(new SlackPeople(SlackFixture.TRANSACTIONS, slack, "T-NEW", () -> {}).look(org.tenant).unreachable()).as("the link belongs to another workspace")
                .extracting(Unreachable::problem).containsExactly(Problem.NOBODY);

        slack.member(new SlackUser("U9", org.workspace, Optional.of("carol.new@acme.test"), false, true, false));
        assertThat(problems()).as("left the workspace").containsExactly(Problem.NOT_A_FULL_MEMBER);
        slack.members.clear();
        assertThat(problems()).containsExactly(Problem.NOBODY);
    }

    /** Somebody got a new address in the org file as if they were a new person. Their Slack account still belongs to the former entry. */
    @Test
    void anAccountThatBelongsToAnotherEntryIsNoUse() {
        org.holdNode();
        link("U1", addUser("carla@acme.test", "Carla"));
        slack.member(new SlackUser("U1", org.workspace, Optional.of("carol@acme.test"), false, false, false));

        assertThat(people.look(org.tenant).unreachable()).containsExactly(
                new Unreachable("Carol", "carol@acme.test", List.of("Frontend lead"), Problem.LINKED_TO_SOMEBODY_ELSE, Optional.of(new SlackPeople.Link("U1", "Carla"))));

        deactivate("Carla");
        assertThat(problems()).as("the link moves at the first message").isEmpty();
        assertThat(slack.calls).as("the check itself moves nothing").allMatch(call -> call.startsWith("users."));
        SlackFixture.TRANSACTIONS.runInTenant(org.tenant, tx -> tx.sql("update users set status = 'active', deactivated_at = null").update());
        assertThat(problems()).containsExactly(Problem.LINKED_TO_SOMEBODY_ELSE);

        SlackFixture.TRANSACTIONS.runInTenant(org.tenant, tx -> tx.sql("update chat_identities set workspace_id = workspace_id || '-old'").update());
        assertThat(problems()).as("an account of another workspace with the same id").isEmpty();
    }

    /** The check is only worth something if it says the same as the code that sends the messages. */
    @Test
    void itAgreesWithWhoReallyGetsMessages() {
        List<Consumer<SlackPeopleIT>> situations = List.of(
                one -> { },
                one -> one.member(one.org.workspace, false, false, false),
                one -> one.member(one.org.workspace, true, false, false),
                one -> one.member(one.org.workspace, false, true, false),
                one -> one.member(one.org.workspace, false, false, true),
                one -> one.member("T-OTHER", false, false, false),
                one -> {
                    one.member(one.org.workspace, false, false, true);
                    one.link("U1", one.org.user);
                },
                one -> {
                    one.member("T-OTHER", false, false, false);
                    one.link("U1", one.org.user);
                },
                one -> {
                    one.member(one.org.workspace, false, false, false);
                    one.link("U1", one.addUser("carla@acme.test", "Carla"));
                },
                one -> {
                    one.member(one.org.workspace, false, false, false);
                    one.link("U1", one.addUser("carla@acme.test", "Carla"));
                    one.deactivate("Carla");
                },
                one -> {
                    one.member(one.org.workspace, false, false, false);
                    one.deactivate("Carol");
                });
        List<Boolean> reached = new ArrayList<>();
        for (Consumer<SlackPeopleIT> situation : situations) {
            SlackPeopleIT one = new SlackPeopleIT();
            one.org.holdNode();
            situation.accept(one);
            boolean fine = one.problems().isEmpty();
            assertThat(new SlackIdentities(SlackFixture.TRANSACTIONS, one.slack, one.org.workspace).slackUser(one.org.tenant, new UserId(one.org.user)).isPresent())
                    .as("situation " + reached.size()).isEqualTo(fine);
            reached.add(fine);
        }
        assertThat(reached).containsExactly(false, true, false, false, false, false, true, true, false, true, false);
    }

    private void deactivate(String name) {
        SlackFixture.TRANSACTIONS.runInTenant(org.tenant, tx -> tx.sql("update users set status = 'deactivated', deactivated_at = now() where display_name = ?").param(name).update());
    }

    private void member(String workspace, boolean bot, boolean deleted, boolean guest) {
        slack.member(new SlackUser("U1", workspace, Optional.of("carol@acme.test"), bot, deleted, guest));
    }

    private UUID addUser(String email, String name) {
        UUID id = Uuid7.generate();
        SlackFixture.TRANSACTIONS.runInTenant(org.tenant, tx -> tx.sql("insert into users (id, tenant_id, email, display_name) values (?, ?, ?, ?)")
                .params(id, org.tenant.value(), email, name).update());
        return id;
    }

    private void link(String account, UUID user) {
        SlackFixture.TRANSACTIONS.runInTenant(org.tenant, tx -> tx.sql("""
                        insert into chat_identities (id, tenant_id, user_id, provider, workspace_id, external_user_id) values (?, ?, ?, 'slack', ?, ?)""")
                .params(Uuid7.generate(), org.tenant.value(), user, org.workspace, account).update());
    }

    @Test
    void whoeverCoversForSomebodyCountsAlsoBeforeItStarts() {
        hold("delegate", "now() + interval '2 days'", "now() + interval '9 days'");
        hold("delegate", "now() + interval '20 days'", "now() + interval '29 days'");
        assertThat(people.look(org.tenant).unreachable()).singleElement().satisfies(one -> assertThat(one.positions()).containsExactly("Frontend lead"));
        assertThat(problems()).containsExactly(Problem.NOBODY);
    }

    @Test
    void whoeverHoldsNothingAnyMoreDoesNotMatter() {
        hold("holder", "now() - interval '9 days'", "now() - interval '1 day'");
        assertThat(people.look(org.tenant)).isEqualTo(new SlackPeople.Result(0, List.of()));
        org.holdNode();
        SlackFixture.TRANSACTIONS.runInTenant(org.tenant, tx -> tx.sql("update nodes set status = 'archived', archived_at = now() where id = ?").param(org.node).update());
        assertThat(people.look(org.tenant).people()).isZero();
    }

    @Test
    void whoeverWasDeactivatedInOrgAskGetsNoQuestions() {
        org.holdNode();
        SlackFixture.TRANSACTIONS.runInTenant(org.tenant, tx -> tx.sql("update users set status = 'deactivated', deactivated_at = now() where id = ?").param(org.user).update());

        assertThat(problems()).containsExactly(Problem.DEACTIVATED);
        assertThat(slack.calls).isEmpty();
    }

    /** Whoever runs the check may not know that there is a private graph (FR-D2). */
    @Test
    void positionsInPrivateGraphsAreNotMentioned() {
        org.holdNode();
        UUID graph = Uuid7.generate();
        SlackFixture.TRANSACTIONS.runInTenant(org.tenant, tx -> {
            tx.sql("insert into graphs (id, tenant_id, kind, name, owner_user_id, anchor_node_id) values (?, ?, 'private', 'P', ?, ?)")
                    .params(graph, org.tenant.value(), org.user, org.node).update();
            tx.sql("insert into nodes (id, tenant_id, graph_id, title) values (?, ?, ?, 'Secret plans')").params(Uuid7.generate(), org.tenant.value(), graph).update();
            tx.sql("""
                            insert into node_assignments (id, tenant_id, node_id, user_id, kind, starts_at)
                            select gen_random_uuid(), tenant_id, id, ?, 'holder', now() - interval '1 day' from nodes where title = 'Secret plans'""").param(org.user).update();
        });

        assertThat(people.look(org.tenant).unreachable()).singleElement().satisfies(one -> assertThat(one.positions()).containsExactly("Frontend lead"));
    }

    @Test
    void itWaitsWhenSlackAsksItToAndGivesUpAfterAWhile() {
        org.holdNode();
        int[] asked = {0};
        SlackException busy = new SlackException(SlackException.Kind.TRANSIENT, "slack users.lookupByEmail: HTTP 429");
        slack.beforeRead = () -> {
            if (asked[0]++ < 3) {
                throw busy;
            }
        };
        assertThat(problems()).containsExactly(Problem.NOBODY);
        assertThat(pauses).hasSize(3);

        slack.beforeRead = () -> {
            throw busy;
        };
        assertThatThrownBy(() -> people.look(org.tenant)).isSameAs(busy);
        pauses.clear();
        SlackException refused = new SlackException(SlackException.Kind.PERMANENT, "slack users.lookupByEmail: missing_scope");
        slack.beforeRead = () -> {
            throw refused;
        };
        assertThatThrownBy(() -> people.look(org.tenant)).isSameAs(refused);
        assertThat(pauses).as("waiting wouldn't help").isEmpty();
    }

    private List<Problem> problems() {
        return people.look(org.tenant).unreachable().stream().map(Unreachable::problem).toList();
    }

    private void hold(String kind, String from, String to) {
        SlackFixture.TRANSACTIONS.runInTenant(org.tenant, tx -> tx.sql(
                        "insert into node_assignments (id, tenant_id, node_id, user_id, kind, starts_at, ends_at) values (?, ?, ?, ?, ?, " + from + ", " + to + ")")
                .params(Uuid7.generate(), org.tenant.value(), org.node, org.user, kind).update());
    }

    private int links() {
        return SlackFixture.TRANSACTIONS.inTenant(org.tenant, tx -> tx.sql("select count(*) from chat_identities").query(Integer.class).single());
    }
}
