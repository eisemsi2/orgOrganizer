package com.orgask.orchestration.workflow;

import com.orgask.orchestration.hold.HoldCondition;
import com.orgask.orchestration.hold.HoldPolicy;
import com.orgask.orchestration.hold.TimeoutAction;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.util.Arrays;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * Reads hold policies and keeps the copy a task routed with (ADR-0022 §1). Run inside a tenant transaction: RLS
 * limits rows to that tenant. Database values are the enum names in lower case ({@code conflict},
 * {@code release_marked}); V10's CHECKs accept only those, so an unknown value here is a bug, not user input.
 */
final class HoldPolicyQueries {

    /** The node's own policy, else the tenant default, else {@link HoldPolicy#DEFAULT}. */
    HoldPolicy policyFor(JdbcClient tx, UUID nodeId) {
        return tx.sql("""
                        select hold_when, on_timeout, (extract(epoch from reserve) * 1000)::bigint as reserve_ms
                        from hold_policies
                        where node_id = ? or node_id is null
                        order by node_id nulls last
                        limit 1
                        """)
                .param(nodeId)
                .query(HoldPolicyQueries::map)
                .optional()
                .orElse(HoldPolicy.DEFAULT);
    }

    /** The policy the task routed with; empty when its node can't hold (ADR-0022 §1). */
    Optional<HoldPolicy> snapshotOf(JdbcClient tx, UUID taskId) {
        return tx.sql("""
                        select array(select jsonb_array_elements_text(hold_policy -> 'hold_when')) as hold_when,
                               hold_policy ->> 'on_timeout' as on_timeout, (hold_policy ->> 'reserve_ms')::bigint as reserve_ms
                        from tasks where id = ? and hold_policy is not null
                        """)
                .param(taskId)
                .query(HoldPolicyQueries::map)
                .optional();
    }

    /** Stores the policy and the time it kept back on the task, so the hold check later uses the same policy. */
    void snapshot(JdbcClient tx, UUID taskId, HoldPolicy policy, long reservedMillis) {
        String[] holdWhen = policy.holdWhen().stream().map(HoldPolicyQueries::dbValue).sorted().toArray(String[]::new);
        tx.sql("""
                        update tasks
                        set hold_policy = jsonb_build_object('hold_when', to_jsonb(?::text[]), 'on_timeout', ?::text,
                                'reserve_ms', ?::bigint, 'reserved_ms', ?::bigint)
                        where id = ?
                        """)
                .params(holdWhen, policy.onTimeout().map(HoldPolicyQueries::dbValue).orElse(null),
                        policy.reserve().toMillis(), reservedMillis, taskId)
                .update();
    }

    private static HoldPolicy map(ResultSet rs, int row) throws SQLException {
        Set<HoldCondition> holdWhen = Arrays.stream((String[]) rs.getArray("hold_when").getArray())
                .map(value -> HoldCondition.valueOf(value.toUpperCase(Locale.ROOT)))
                .collect(Collectors.toUnmodifiableSet());
        Optional<TimeoutAction> onTimeout = Optional.ofNullable(rs.getString("on_timeout"))
                .map(value -> TimeoutAction.valueOf(value.toUpperCase(Locale.ROOT)));
        return new HoldPolicy(holdWhen, onTimeout, Duration.ofMillis(rs.getLong("reserve_ms")));
    }

    private static String dbValue(Enum<?> value) {
        return value.name().toLowerCase(Locale.ROOT);
    }
}
