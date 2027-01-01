package com.orgask.channel.slack;

import com.orgask.core.TenantId;
import com.orgask.persistence.TenantTransactions;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Supplier;

/**
 * Who would never hear about a question, because Slack doesn't know them (ADR-0038). It has the rules of {@link SlackIdentities#slackUser},
 * but it links nobody, so looking changes nothing. A test compares the two.
 */
public final class SlackPeople {

    /** With pauses of some seconds, Slack's limit per minute has passed by then. */
    private static final int TRIES = 10;

    public enum Problem {
        /** No member has the address. */
        NOBODY,
        /** A guest, a bot, or somebody who left. */
        NOT_A_FULL_MEMBER,
        OTHER_WORKSPACE,
        /** That one is active, so the link doesn't move by itself. */
        LINKED_TO_SOMEBODY_ELSE,
        /** In OrgAsk, whatever Slack says. */
        DEACTIVATED
    }

    /** A Slack account, by its id, and the name of whom it belongs to in OrgAsk. */
    public record Link(String account, String person) {}

    /**
     * @param positions that this person holds or covers; those in private graphs aren't named
     * @param link      for {@link Problem#LINKED_TO_SOMEBODY_ELSE}
     */
    public record Unreachable(String name, String email, List<String> positions, Problem problem, Optional<Link> link) {}

    /** @param people how many hold or cover a position */
    public record Result(int people, List<Unreachable> unreachable) {}

    private record Holder(String name, String email, boolean active, Optional<String> slackId, List<String> positions) {
        Optional<Unreachable> unreachable(Problem problem) {
            return Optional.of(new Unreachable(name, email, positions, problem, Optional.empty()));
        }
    }

    private final TenantTransactions transactions;
    private final SlackApi slack;
    private final String workspaceId;
    private final Runnable pause;

    /** @param pause before Slack is asked again, if it was too much at once */
    public SlackPeople(TenantTransactions transactions, SlackApi slack, String workspaceId, Runnable pause) {
        this.transactions = Objects.requireNonNull(transactions, "transactions");
        this.slack = Objects.requireNonNull(slack, "slack");
        this.workspaceId = Objects.requireNonNull(workspaceId, "workspaceId");
        this.pause = Objects.requireNonNull(pause, "pause");
    }

    /** @throws SlackException if Slack refuses, or is still too busy after a while */
    public Result look(TenantId company) {
        List<Holder> holders = holders(company);
        List<Unreachable> unreachable = new ArrayList<>();
        for (Holder holder : holders) {
            problem(company, holder).ifPresent(unreachable::add);
        }
        return new Result(holders.size(), List.copyOf(unreachable));
    }

    private Optional<Unreachable> problem(TenantId company, Holder holder) {
        if (!holder.active()) {
            return holder.unreachable(Problem.DEACTIVATED);
        }
        if (holder.slackId().isPresent()) {   // it's only looked at when the link is made, so a guest still gets messages later
            Optional<SlackUser> linked = patiently(() -> slack.user(holder.slackId().get()));
            return linked.isEmpty() ? holder.unreachable(Problem.NOBODY) : linked.get().deleted() ? holder.unreachable(Problem.NOT_A_FULL_MEMBER) : Optional.empty();
        }
        Optional<SlackUser> member = patiently(() -> slack.userByEmail(holder.email()));
        if (member.isEmpty()) {
            return holder.unreachable(Problem.NOBODY);
        }
        if (!member.get().fullMember()) {
            return holder.unreachable(Problem.NOT_A_FULL_MEMBER);
        }
        if (!member.get().teamId().equals(workspaceId)) {
            return holder.unreachable(Problem.OTHER_WORKSPACE);
        }
        return owner(company, member.get().id()).map(owner -> new Unreachable(holder.name(), holder.email(), holder.positions(), Problem.LINKED_TO_SOMEBODY_ELSE,
                Optional.of(new Link(member.get().id(), owner))));
    }

    /** Whom a Slack account belongs to, if that one is active. It can't be the one who is being looked up, because that one has no link. */
    private Optional<String> owner(TenantId company, String account) {
        return transactions.inTenant(company, tx -> tx.sql("""
                        select u.display_name from chat_identities ci join users u on u.id = ci.user_id
                        where ci.provider = 'slack' and ci.workspace_id = ? and ci.external_user_id = ? and u.status = 'active'""")
                .params(workspaceId, account).query(String.class).optional());
    }

    private <T> T patiently(Supplier<T> call) {
        for (int attempt = 1; ; attempt++) {
            try {
                return call.get();
            } catch (SlackException e) {
                if (!e.retryable() || attempt == TRIES) {
                    throw e;
                }
                pause.run();
            }
        }
    }

    private List<Holder> holders(TenantId company) {
        return transactions.inTenant(company, tx -> tx.sql("""
                        select u.display_name, u.email, u.status = 'active' as active,
                               (select ci.external_user_id from chat_identities ci
                                where ci.user_id = u.id and ci.provider = 'slack' and ci.workspace_id = ?
                                order by ci.created_at limit 1) as slack_id,
                               array_agg(distinct n.title order by n.title) as positions
                        from users u
                        join node_assignments a on a.user_id = u.id and (a.ends_at is null or a.ends_at > now())
                        join nodes n on n.id = a.node_id and n.status = 'active'
                        join graphs g on g.id = n.graph_id and g.kind = 'canonical'
                        group by u.id
                        order by u.display_name, u.email""")
                .param(workspaceId)
                .query((rs, row) -> new Holder(rs.getString("display_name"), rs.getString("email"), rs.getBoolean("active"),
                        Optional.ofNullable(rs.getString("slack_id")), Arrays.asList((String[]) rs.getArray("positions").getArray())))
                .list());
    }
}
