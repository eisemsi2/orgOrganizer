package com.orgask.orchestration;

import com.orgask.authz.Authorizer;
import com.orgask.authz.Consistency;
import com.orgask.authz.ObjectRef;
import com.orgask.authz.SubjectRef;
import com.orgask.core.TenantId;
import com.orgask.core.UserId;
import com.orgask.orchestration.workflow.CaseLimits;
import com.orgask.persistence.TenantTransactions;
import java.time.Duration;
import java.util.Map;
import java.util.Objects;
import org.springframework.jdbc.core.simple.JdbcClient;

/** Tenant-wide settings only tenant admins change: for now the default case timeout (ADR-0022 §6). */
public final class TenantSettingsService {

    private final TenantTransactions transactions;
    private final Authorizer authorizer;

    public TenantSettingsService(TenantTransactions transactions, Authorizer authorizer) {
        this.transactions = Objects.requireNonNull(transactions);
        this.authorizer = Objects.requireNonNull(authorizer);
    }

    public CaseTimeoutView defaultCaseTimeout(TenantId tenant, UserId user) {
        requireAdmin(authorizer, tenant, user);
        return transactions.inTenant(tenant, tx -> caseTimeout(tx, tenant));
    }

    /** Applies to cases asked after it without their own timeout; running cases keep their deadline. */
    public CaseTimeoutView setDefaultCaseTimeout(TenantId tenant, UserId user, Duration timeout) {
        requireAdmin(authorizer, tenant, user);
        if (timeout == null || timeout.toMillis() < CaseLimits.MIN_DURATION_MILLIS
                || timeout.toMillis() > CaseLimits.MAX_TIMEOUT_MILLIS) {
            throw new IllegalArgumentException("timeout must be between 1 minute and 30 days");
        }
        return transactions.inTenant(tenant, tx -> {
            tx.sql("update tenants set default_case_timeout = ? * interval '1 millisecond' where id = ?")
                    .params(timeout.toMillis(), tenant.value()).update();
            audit(tx, tenant, user, timeout.toString());
            return caseTimeout(tx, tenant);
        });
    }

    /** Cases asked without a timeout run for 3 days again. */
    public CaseTimeoutView clearDefaultCaseTimeout(TenantId tenant, UserId user) {
        requireAdmin(authorizer, tenant, user);
        return transactions.inTenant(tenant, tx -> {
            if (tx.sql("update tenants set default_case_timeout = null where id = ? and default_case_timeout is not null")
                    .param(tenant.value()).update() > 0) {
                audit(tx, tenant, user, "");
            }
            return caseTimeout(tx, tenant);
        });
    }

    /** Tenant admins only; anyone else gets "not found", as for anything they can't see. */
    static void requireAdmin(Authorizer authorizer, TenantId tenant, UserId user) {
        if (!authorizer.check(ObjectRef.of("tenant", tenant.value()), "is_admin", SubjectRef.user(user.value()),
                Consistency.fullyConsistent())) {
            throw new NotFoundException("no tenant settings you can change");
        }
    }

    /**
     * The tenant's default timeout in milliseconds, or null when none is set. {@code tenants} has no RLS, so the
     * tenant is named explicitly.
     */
    static Long defaultCaseTimeoutMillis(JdbcClient tx, TenantId tenant) {
        return tx.sql("select (extract(epoch from default_case_timeout) * 1000)::bigint from tenants where id = ?")
                .param(tenant.value()).query(Long.class).optional().orElse(null);
    }

    private static CaseTimeoutView caseTimeout(JdbcClient tx, TenantId tenant) {
        Long millis = defaultCaseTimeoutMillis(tx, tenant);
        return millis != null
                ? new CaseTimeoutView(Duration.ofMillis(millis).toString(), "tenant")
                : new CaseTimeoutView(Duration.ofMillis(CaseLimits.defaults().timeoutMillis()).toString(), "built_in");
    }

    private static void audit(JdbcClient tx, TenantId tenant, UserId user, String timeout) {
        tx.sql("""
                        insert into audit_events (tenant_id, actor_kind, actor_user_id, action, object_type, object_id, details)
                        values (?, 'user', ?, 'tenant_settings.updated', 'tenant', ?, ?::jsonb)""")
                .params(tenant.value(), user.value(), tenant.value(), Json.object(Map.of("defaultCaseTimeout", timeout)))
                .update();
    }
}
