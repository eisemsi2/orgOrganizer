package com.orgask.orchestration;

import com.orgask.authz.Authorizer;
import com.orgask.authz.Consistency;
import com.orgask.authz.ObjectRef;
import com.orgask.authz.SubjectRef;
import com.orgask.core.TenantId;
import com.orgask.core.UserId;
import com.orgask.core.Uuid7;
import com.orgask.orchestration.hold.HoldCondition;
import com.orgask.orchestration.hold.HoldPolicy;
import com.orgask.orchestration.hold.TimeoutAction;
import com.orgask.persistence.TenantTransactions;
import java.time.Duration;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * Reads and sets hold policies (ADR-0022 §1, AC12). A node's policy is for those who may {@code configure} it: its
 * holder and the managers above it. The tenant default is for tenant admins. Anyone else gets "not found", so the
 * API doesn't tell them whether the node exists.
 *
 * <p>A change applies to cases that route after it: a task keeps the policy it routed with (the snapshot), so a
 * running case's deadlines and holds still agree.
 */
public final class HoldPolicyService {

    private final TenantTransactions transactions;
    private final Authorizer authorizer;

    public HoldPolicyService(TenantTransactions transactions, Authorizer authorizer) {
        this.transactions = Objects.requireNonNull(transactions);
        this.authorizer = Objects.requireNonNull(authorizer);
    }

    /** The policy that applies to the node: its own, else the tenant default, else the built-in one. */
    public HoldPolicyView nodePolicy(TenantId tenant, UserId user, UUID nodeId) {
        requireConfigure(tenant, user, nodeId);
        return transactions.inTenant(tenant, tx -> applying(tx, nodeId));
    }

    public HoldPolicyView setNodePolicy(TenantId tenant, UserId user, UUID nodeId, HoldPolicySettings settings) {
        requireConfigure(tenant, user, nodeId);
        HoldPolicy policy = parse(settings);
        return transactions.inTenant(tenant, tx -> {
            store(tx, tenant, nodeId, policy, user);
            audit(tx, tenant, user, "hold_policy.updated", "node", nodeId, policy);
            return applying(tx, nodeId);
        });
    }

    /** Removes the node's own policy; it then follows the tenant default. Returns the policy that now applies. */
    public HoldPolicyView clearNodePolicy(TenantId tenant, UserId user, UUID nodeId) {
        requireConfigure(tenant, user, nodeId);
        return transactions.inTenant(tenant, tx -> {
            if (tx.sql("delete from hold_policies where node_id = ?").param(nodeId).update() > 0) {
                audit(tx, tenant, user, "hold_policy.cleared", "node", nodeId, null);
            }
            return applying(tx, nodeId);
        });
    }

    /** The tenant default, else the built-in one. */
    public HoldPolicyView tenantDefault(TenantId tenant, UserId user) {
        requireAdmin(tenant, user);
        return transactions.inTenant(tenant, tx -> applying(tx, null));
    }

    public HoldPolicyView setTenantDefault(TenantId tenant, UserId user, HoldPolicySettings settings) {
        requireAdmin(tenant, user);
        HoldPolicy policy = parse(settings);
        return transactions.inTenant(tenant, tx -> {
            store(tx, tenant, null, policy, user);
            audit(tx, tenant, user, "hold_policy.updated", "tenant", tenant.value(), policy);
            return applying(tx, null);
        });
    }

    public HoldPolicyView clearTenantDefault(TenantId tenant, UserId user) {
        requireAdmin(tenant, user);
        return transactions.inTenant(tenant, tx -> {
            if (tx.sql("delete from hold_policies where node_id is null").update() > 0) {
                audit(tx, tenant, user, "hold_policy.cleared", "tenant", tenant.value(), null);
            }
            return applying(tx, null);
        });
    }

    // ------------------------------------------------------------------ input

    /** Checks what the caller sent: only conditions and actions that are built, and the reserve's range. */
    static HoldPolicy parse(HoldPolicySettings settings) {
        if (settings == null || settings.holdWhen() == null) {
            throw new IllegalArgumentException("holdWhen is required ([] means never hold)");
        }
        Set<HoldCondition> holdWhen = new LinkedHashSet<>();
        for (String value : settings.holdWhen()) {
            holdWhen.add(Arrays.stream(HoldCondition.values()).filter(c -> dbValue(c).equals(value)).findFirst()
                    .orElseThrow(() -> new IllegalArgumentException("unknown condition '" + value + "'; one of "
                            + names(HoldCondition.values()))));
        }
        Optional<TimeoutAction> onTimeout = Optional.ofNullable(settings.onTimeout())
                .map(value -> Arrays.stream(TimeoutAction.values()).filter(a -> dbValue(a).equals(value)).findFirst()
                        .orElseThrow(() -> new IllegalArgumentException("unknown onTimeout '" + value + "'; one of "
                                + names(TimeoutAction.values()))));
        Duration reserve = settings.reserve() != null ? settings.reserve() : HoldPolicy.DEFAULT.reserve();
        return new HoldPolicy(holdWhen, onTimeout, reserve);   // checks the reserve's range
    }

    // ------------------------------------------------------------------ access

    private void requireConfigure(TenantId tenant, UserId user, UUID nodeId) {
        boolean allowed = authorizer.check(ObjectRef.of("node", nodeId), "configure", SubjectRef.user(user.value()),
                Consistency.fullyConsistent())
                && transactions.inTenant(tenant, tx -> tx.sql("select count(*) from nodes where id = ?")
                        .param(nodeId).query(Long.class).single() == 1);
        if (!allowed) {
            throw new NotFoundException("no node " + nodeId + " you can configure");
        }
    }

    private void requireAdmin(TenantId tenant, UserId user) {
        if (!authorizer.check(ObjectRef.of("tenant", tenant.value()), "is_admin", SubjectRef.user(user.value()),
                Consistency.fullyConsistent())) {
            throw new NotFoundException("no tenant settings you can change");
        }
    }

    // ------------------------------------------------------------------ storage

    private static void store(JdbcClient tx, TenantId tenant, UUID nodeId, HoldPolicy policy, UserId user) {
        String target = nodeId != null ? "(tenant_id, node_id) where node_id is not null" : "(tenant_id) where node_id is null";
        tx.sql("""
                        insert into hold_policies (id, tenant_id, node_id, hold_when, on_timeout, reserve, updated_by)
                        values (?, ?, ?, ?::text[], ?, ? * interval '1 millisecond', ?)
                        on conflict %s do update
                        set hold_when = excluded.hold_when, on_timeout = excluded.on_timeout, reserve = excluded.reserve,
                            updated_by = excluded.updated_by, updated_at = now()
                        """.formatted(target))
                .params(Uuid7.generate(), tenant.value(), nodeId,
                        policy.holdWhen().stream().map(HoldPolicyService::dbValue).sorted().toArray(String[]::new),
                        policy.onTimeout().map(HoldPolicyService::dbValue).orElse(null), policy.reserve().toMillis(),
                        user.value())
                .update();
    }

    /** The node's own policy, else the tenant default; with a null node, the tenant default. Else the built-in one. */
    private static HoldPolicyView applying(JdbcClient tx, UUID nodeId) {
        return tx.sql("""
                        select node_id, hold_when, on_timeout, (extract(epoch from reserve) * 1000)::bigint as reserve_ms,
                               updated_by, updated_at
                        from hold_policies
                        where node_id = ? or node_id is null
                        order by node_id nulls last
                        limit 1""")
                .param(nodeId)
                .query((rs, row) -> new HoldPolicyView(rs.getObject("node_id") != null ? "node" : "tenant",
                        List.of((String[]) rs.getArray("hold_when").getArray()), rs.getString("on_timeout"),
                        Duration.ofMillis(rs.getLong("reserve_ms")).toString(), rs.getObject("updated_by", UUID.class),
                        CaseService.instant(rs, "updated_at")))
                .optional()
                .orElseGet(() -> new HoldPolicyView("built_in",
                        HoldPolicy.DEFAULT.holdWhen().stream().map(HoldPolicyService::dbValue).sorted().toList(),
                        HoldPolicy.DEFAULT.onTimeout().map(HoldPolicyService::dbValue).orElse(null),
                        HoldPolicy.DEFAULT.reserve().toString(), null, null));
    }

    /** Ids and the policy's values only: a policy holds no private content. */
    private static void audit(JdbcClient tx, TenantId tenant, UserId user, String action, String objectType,
            UUID objectId, HoldPolicy policy) {
        Map<String, String> details = policy == null ? Map.of() : Map.of(
                "holdWhen", String.join(",", policy.holdWhen().stream().map(HoldPolicyService::dbValue).sorted().toList()),
                "onTimeout", policy.onTimeout().map(HoldPolicyService::dbValue).orElse(""),
                "reserve", policy.reserve().toString());
        tx.sql("""
                        insert into audit_events (tenant_id, actor_kind, actor_user_id, action, object_type, object_id, details)
                        values (?, 'user', ?, ?, ?, ?, ?::jsonb)""")
                .params(tenant.value(), user.value(), action, objectType, objectId, Json.object(details))
                .update();
    }

    private static String dbValue(Enum<?> value) {
        return value.name().toLowerCase(Locale.ROOT);
    }

    private static String names(Enum<?>[] values) {
        return String.join(", ", Arrays.stream(values).map(HoldPolicyService::dbValue).toList());
    }
}
