package com.orgask.channel.slack;

import com.orgask.core.TenantId;
import com.orgask.core.UserId;
import com.orgask.core.Uuid7;
import com.orgask.persistence.TenantTransactions;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * Links Slack members to OrgAsk users by email on first contact, in {@code chat_identities} (ADR-0020). Only full
 * members of the configured workspace are linked, and only to an active user with exactly that email; a link to a
 * user who was deactivated later stops working without being deleted. Slack is called between transactions, never
 * inside one.
 */
public final class SlackIdentities {

    private static final String PROVIDER = "slack";

    private final TenantTransactions transactions;
    private final SlackApi slack;
    private final String workspaceId;

    public SlackIdentities(TenantTransactions transactions, SlackApi slack, String workspaceId) {
        this.transactions = Objects.requireNonNull(transactions, "transactions");
        this.slack = Objects.requireNonNull(slack, "slack");
        this.workspaceId = Objects.requireNonNull(workspaceId, "workspaceId");
    }

    /** The OrgAsk user acting in Slack, or empty if they aren't set up in OrgAsk. */
    public Optional<UserId> user(TenantId tenant, String slackUserId) {
        record Linked(UUID user, boolean active) {}
        Optional<Linked> linked = transactions.inTenant(tenant, tx -> tx.sql("""
                        select ci.user_id, u.status = 'active' as active
                        from chat_identities ci join users u on u.id = ci.user_id
                        where ci.provider = ? and ci.workspace_id = ? and ci.external_user_id = ?
                        """)
                .params(PROVIDER, workspaceId, slackUserId)
                .query((rs, row) -> new Linked(rs.getObject("user_id", UUID.class), rs.getBoolean("active")))
                .optional());
        if (linked.filter(Linked::active).isPresent()) {
            return linked.map(l -> new UserId(l.user()));
        }
        return slack.user(slackUserId)
                .filter(this::linkable)
                .flatMap(member -> link(tenant, member));
    }

    /** The Slack member to notify for an OrgAsk user, or empty if they can't be found in this workspace. */
    public Optional<String> slackUser(TenantId tenant, UserId user) {
        record Known(String email, boolean active, String slackId) {}
        Optional<Known> known = transactions.inTenant(tenant, tx -> tx.sql("""
                        select u.email, u.status = 'active' as active,
                               (select ci.external_user_id from chat_identities ci
                                where ci.user_id = u.id and ci.provider = ? and ci.workspace_id = ?
                                order by ci.created_at limit 1) as slack_id
                        from users u where u.id = ?
                        """)
                .params(PROVIDER, workspaceId, user.value())
                .query((rs, row) -> new Known(rs.getString("email"), rs.getBoolean("active"), rs.getString("slack_id")))
                .optional());
        if (known.isEmpty() || !known.get().active()) {
            return Optional.empty();
        }
        if (known.get().slackId() != null) {
            return Optional.of(known.get().slackId());
        }
        return slack.userByEmail(known.get().email())
                .filter(this::linkable)
                .filter(member -> link(tenant, member).filter(user::equals).isPresent())
                .map(SlackUser::id);
    }

    private boolean linkable(SlackUser member) {
        return member.fullMember() && member.teamId().equals(workspaceId);
    }

    /** Links the member to the one active user with their email; empty if there isn't exactly one, or if the link is somebody else's. */
    private Optional<UserId> link(TenantId tenant, SlackUser member) {
        String email = member.email().orElseThrow();
        return transactions.inTenant(tenant, tx -> {
            List<UUID> matches = tx.sql("select id from users where lower(email) = lower(?) and status = 'active'")
                    .param(email)
                    .query(UUID.class)
                    .list();
            if (matches.size() != 1) {
                return Optional.empty();
            }
            takeOver(tx, tenant, member.id(), matches.getFirst());
            tx.sql("""
                            insert into chat_identities (id, tenant_id, user_id, provider, workspace_id, external_user_id)
                            values (?, ?, ?, ?, ?, ?)
                            on conflict (provider, workspace_id, external_user_id) do nothing
                            """)
                    .params(Uuid7.generate(), tenant.value(), matches.getFirst(), PROVIDER, workspaceId, member.id())
                    .update();
            return linkedUser(tx, member.id());
        });
    }

    /**
     * A link that somebody left behind moves on. Somebody active keeps theirs (ADR-0020, #86), also if they come back at this very moment:
     * both rows are locked, so Postgres waits for that and looks again.
     */
    private void takeOver(JdbcClient tx, TenantId tenant, String slackUserId, UUID user) {
        tx.sql("""
                        with former as (
                            select ci.id, ci.user_id from chat_identities ci join users u on u.id = ci.user_id
                            where ci.provider = :provider and ci.workspace_id = :workspace and ci.external_user_id = :account
                              and u.status = 'deactivated'
                            for update of ci for share of u),
                        moved as (
                            update chat_identities ci set user_id = :user from former where ci.id = former.id returning ci.id, former.user_id as was)
                        insert into audit_events (tenant_id, actor_kind, action, object_type, object_id, details)
                        select :tenant, 'system', 'chat_identity.moved', 'chat_identity', id, jsonb_build_object('from', was, 'to', :user::text) from moved""")
                .param("provider", PROVIDER).param("workspace", workspaceId).param("account", slackUserId).param("user", user).param("tenant", tenant.value())
                .update();
    }

    /** The user this member is linked to in the current tenant (a concurrent request may have linked first). */
    private Optional<UserId> linkedUser(JdbcClient tx, String slackUserId) {
        return tx.sql("""
                        select user_id from chat_identities
                        where provider = ? and workspace_id = ? and external_user_id = ?
                        """)
                .params(PROVIDER, workspaceId, slackUserId)
                .query(UUID.class)
                .optional()
                .map(UserId::new);
    }
}
