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
 * Who would never hear about a question, because Slack doesn't know them (ADR-0038). Like {@link SlackIdentities}, but it links nobody, so
 * looking changes nothing.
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
        /** In OrgAsk, whatever Slack says. */
        DEACTIVATED
    }

    /** @param positions that this person holds or covers; those in private graphs aren't named */
    public record Unreachable(String name, String email, List<String> positions, Problem problem) {}

    /** @param people how many hold or cover a position */
    public record Result(int people, List<Unreachable> unreachable) {}

    private record Holder(String name, String email, boolean active, Optional<String> slackId, List<String> positions) {}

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
            problem(holder).ifPresent(problem -> unreachable.add(new Unreachable(holder.name(), holder.email(), holder.positions(), problem)));
        }
        return new Result(holders.size(), List.copyOf(unreachable));
    }

    private Optional<Problem> problem(Holder holder) {
        if (!holder.active()) {
            return Optional.of(Problem.DEACTIVATED);
        }
        Optional<SlackUser> member = patiently(() -> holder.slackId().isPresent() ? slack.user(holder.slackId().get()) : slack.userByEmail(holder.email()));
        return member.isEmpty() ? Optional.of(Problem.NOBODY)
                : !member.get().fullMember() ? Optional.of(Problem.NOT_A_FULL_MEMBER)
                : !member.get().teamId().equals(workspaceId) ? Optional.of(Problem.OTHER_WORKSPACE) : Optional.empty();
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
