package com.orgask.channel.slack;

import com.orgask.core.TenantId;
import com.orgask.core.Uuid7;
import com.orgask.persistence.TenantTransactions;
import com.orgask.testsupport.TestInfrastructure;
import java.util.Locale;
import java.util.UUID;
import javax.sql.DataSource;
import org.springframework.jdbc.core.simple.JdbcClient;

/** A tenant with one node, its holder, an open case and a pending request: the rows Slack code reads and writes. */
final class SlackFixture {

    static final DataSource DATA_SOURCE = TestInfrastructure.database().dataSource();
    static final TenantTransactions TRANSACTIONS = new TenantTransactions(DATA_SOURCE);

    final String workspace = "T" + UUID.randomUUID().toString().substring(0, 8).toUpperCase(Locale.ROOT);
    final TenantId tenant = TenantId.generate();
    final UUID user = Uuid7.generate();
    final UUID graph = Uuid7.generate();
    final UUID node = Uuid7.generate();
    final UUID caseId = Uuid7.generate();
    final UUID task = Uuid7.generate();
    final UUID request = Uuid7.generate();

    SlackFixture() {
        JdbcClient.create(DATA_SOURCE).sql("insert into tenants (id, slug, name) values (?, ?, 'T')")
                .params(tenant.value(), "t-" + tenant.value().toString().substring(24)).update();
        TRANSACTIONS.runInTenant(tenant, tx -> {
            tx.sql("insert into users (id, tenant_id, email, display_name) values (?, ?, 'carol@acme.test', 'Carol')")
                    .params(user, tenant.value()).update();
            tx.sql("insert into graphs (id, tenant_id, kind, name) values (?, ?, 'canonical', 'G')")
                    .params(graph, tenant.value()).update();
            tx.sql("insert into nodes (id, tenant_id, graph_id, title) values (?, ?, ?, 'Frontend lead')")
                    .params(node, tenant.value(), graph).update();
            tx.sql("""
                            insert into cases (id, tenant_id, graph_id, origin_node_id, asker_user_id, question)
                            values (?, ?, ?, ?, ?, 'Is the checkout ready?')""")
                    .params(caseId, tenant.value(), graph, node, user).update();
            tx.sql("""
                            insert into tasks (id, tenant_id, graph_id, case_id, assignee_node_id, question, depth)
                            values (?, ?, ?, ?, ?, 'Is the checkout UI ready?', 0)""")
                    .params(task, tenant.value(), graph, caseId, node).update();
            tx.sql("""
                            insert into hitl_requests (id, tenant_id, task_id, recipient_user_id, kind, channel, due_at)
                            values (?, ?, ?, ?, 'answer', 'web', now() + interval '4 hours')""")
                    .params(request, tenant.value(), task, user).update();
        });
    }

    /** Makes the fixture user the holder of the fixture node and of a new node with this title; returns its id. */
    UUID holdNodes(String otherTitle) {
        UUID other = Uuid7.generate();
        TRANSACTIONS.runInTenant(tenant, tx -> {
            tx.sql("insert into nodes (id, tenant_id, graph_id, parent_id, title) values (?, ?, ?, ?, ?)")
                    .params(other, tenant.value(), graph, node, otherTitle).update();
            for (UUID held : java.util.List.of(node, other)) {
                tx.sql("""
                                insert into node_assignments (id, tenant_id, node_id, user_id, kind, starts_at)
                                values (?, ?, ?, ?, 'holder', now() - interval '1 day')""")
                        .params(Uuid7.generate(), tenant.value(), held, user).update();
            }
        });
        return other;
    }

    /** Makes the fixture user the holder of the fixture node only. */
    void holdNode() {
        TRANSACTIONS.runInTenant(tenant, tx -> tx.sql("""
                        insert into node_assignments (id, tenant_id, node_id, user_id, kind, starts_at)
                        values (?, ?, ?, ?, 'holder', now() - interval '1 day')""")
                .params(Uuid7.generate(), tenant.value(), node, user).update());
    }

    /**
     * Turns the request into a review (ADR-0022): the task's answer is held as a draft, with 3 held claims and one
     * conflict, and the request asks the fixture user to decide it.
     */
    void holdForReview() {
        holdForReview(false);
    }

    /**
     * As {@link #holdForReview()}, or with {@code toolData} a hold of statements the agent based on tool data (ADR-0025
     * §5): 3 held claims, no conflicts, withheld if nobody decides.
     */
    void holdForReview(boolean toolData) {
        UUID draft = Uuid7.generate();
        TRANSACTIONS.runInTenant(tenant, tx -> {
            tx.sql("""
                            insert into responses (id, tenant_id, graph_id, task_id, author_node_id, version, status, kind,
                                                   answer, produced_by)
                            values (?, ?, ?, ?, ?, 1, 'draft', 'answer', 'Held answer.', 'system')""")
                    .params(draft, tenant.value(), graph, task, node).update();
            tx.sql("""
                            insert into holds (id, tenant_id, task_id, draft_response_id, triggered, held_claim_ids,
                                               conflicts, on_timeout, window_ends_at)
                            values (?, ?, ?, ?, ?::text[], array[?, ?, ?]::uuid[],
                                    case when ? then '[]'::jsonb else
                                    jsonb_build_array(jsonb_build_object('claim_id', ?::text, 'confidence', 0.8)) end,
                                    ?, now() + interval '8 hours')""")
                    .params(Uuid7.generate(), tenant.value(), task, draft, toolData ? "{tool_data}" : "{conflict}",
                            Uuid7.generate(), Uuid7.generate(), Uuid7.generate(), toolData, Uuid7.generate(),
                            toolData ? "withhold_held" : "release_marked")
                    .update();
            tx.sql("update hitl_requests set kind = 'review', draft_response_id = ? where id = ?")
                    .params(draft, request).update();
            tx.sql("update tasks set state = 'awaiting_approval' where id = ?").param(task).update();
        });
    }

    /**
     * Turns the request into a hybrid node's request (ADR-0023): the node's agent drafted {@code draft}; at L2 the
     * request asks to approve it, at L1 the draft is the question's notes. The task's deadline is in 8 hours.
     */
    void drafted(String draft, boolean approve) {
        drafted(draft, approve, "[]");
    }

    /** As {@link #drafted(String, boolean)}, partial: {@code gaps} is the draft's {@code responses.gaps} JSON. */
    void drafted(String draft, boolean approve, String gaps) {
        UUID response = Uuid7.generate();
        TRANSACTIONS.runInTenant(tenant, tx -> {
            tx.sql("""
                            insert into responses (id, tenant_id, graph_id, task_id, author_node_id, version, status, kind,
                                                   answer, produced_by, autonomy_level, gaps)
                            values (?, ?, ?, ?, ?, 1, 'draft', ?, ?, 'hybrid', ?, ?::jsonb)""")
                    .params(response, tenant.value(), graph, task, node, gaps.equals("[]") ? "answer" : "partial",
                            draft, approve ? 2 : 1, gaps).update();
            tx.sql("update hitl_requests set kind = ?, draft_response_id = ? where id = ?")
                    .params(approve ? "approve_draft" : "answer", response, request).update();
            tx.sql("update tasks set state = 'awaiting_human', deadline = now() + interval '8 hours' where id = ?")
                    .param(task).update();
        });
    }

    /** The node's agent tried to draft but declined, saying {@code reason}; the request is a plain question. */
    void agentCouldNotDraft(String reason) {
        TRANSACTIONS.runInTenant(tenant, tx -> tx.sql("""
                        insert into responses (id, tenant_id, graph_id, task_id, author_node_id, version, status, kind,
                                               answer, produced_by, autonomy_level)
                        values (?, ?, ?, ?, ?, 1, 'draft', 'declined', ?, 'hybrid', 2)""")
                .params(Uuid7.generate(), tenant.value(), graph, task, node, reason).update());
    }

    /** Another active user in the tenant. */
    UUID otherUser(String email) {
        UUID id = Uuid7.generate();
        TRANSACTIONS.runInTenant(tenant, tx -> tx.sql("insert into users (id, tenant_id, email, display_name) values (?, ?, ?, ?)")
                .params(id, tenant.value(), email, email).update());
        return id;
    }

    /** An earlier request on the fixture's task, to another person, escalated after it lapsed an hour ago (#17). */
    void escalatedFrom(String email, String displayName) {
        UUID other = Uuid7.generate();
        TRANSACTIONS.runInTenant(tenant, tx -> {
            tx.sql("insert into users (id, tenant_id, email, display_name) values (?, ?, ?, ?)")
                    .params(other, tenant.value(), email, displayName).update();
            tx.sql("""
                            insert into hitl_requests (id, tenant_id, task_id, recipient_user_id, kind, channel, status,
                                                       due_at, created_at)
                            values (?, ?, ?, ?, 'answer', 'web', 'escalated', now() - interval '1 hour',
                                    now() - interval '2 hours')""")
                    .params(Uuid7.generate(), tenant.value(), task, other).update();
        });
    }

    SlackUser member(String slackId) {
        return new SlackUser(slackId, workspace, java.util.Optional.of("carol@acme.test"), false, false, false);
    }

    /** The request's delivery channel and its stored channel_ref, as text. */
    String[] delivery() {
        return TRANSACTIONS.inTenant(tenant, tx -> tx.sql("select channel, channel_ref::text from hitl_requests where id = ?")
                .param(request)
                .query((rs, row) -> new String[] {rs.getString(1), rs.getString(2)})
                .single());
    }
}
