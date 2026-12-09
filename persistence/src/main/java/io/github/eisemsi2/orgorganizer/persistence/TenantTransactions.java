package io.github.eisemsi2.orgorganizer.persistence;

import io.github.eisemsi2.orgorganizer.core.TenantId;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.Function;
import javax.sql.DataSource;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Runs work in a transaction bound to one tenant.
 *
 * <p>Each transaction starts with {@code set_config('app.tenant_id', ?, true)}, the transaction-local
 * equivalent of {@code SET LOCAL}. Row-level security policies then restrict every query to that tenant,
 * and the setting disappears at commit or rollback, so pooled connections never carry a tenant over.
 *
 * <p>Always starts a new transaction: tenant work must never join a transaction that may be bound to a
 * different tenant.
 */
public final class TenantTransactions {

    private final JdbcClient jdbc;
    private final TransactionTemplate transactions;

    public TenantTransactions(DataSource dataSource) {
        this(JdbcClient.create(dataSource), new DataSourceTransactionManager(dataSource));
    }

    public TenantTransactions(JdbcClient jdbc, PlatformTransactionManager transactionManager) {
        this.jdbc = Objects.requireNonNull(jdbc, "jdbc");
        this.transactions = new TransactionTemplate(transactionManager);
        this.transactions.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    public <T> T inTenant(TenantId tenant, Function<JdbcClient, T> work) {
        Objects.requireNonNull(tenant, "tenant");
        T result = transactions.execute(status -> {
            jdbc.sql("select set_config('app.tenant_id', ?, true)")
                    .param(tenant.toString())
                    .query(String.class)
                    .single();
            return work.apply(jdbc);
        });
        return result;
    }

    public void runInTenant(TenantId tenant, Consumer<JdbcClient> work) {
        inTenant(tenant, jdbc -> {
            work.accept(jdbc);
            return Boolean.TRUE;
        });
    }

    /** All tenant ids. The {@code tenants} table has no RLS, so background workers can iterate it. */
    public List<TenantId> tenantIds() {
        return jdbc.sql("select id from tenants order by id").query(UUID.class).list().stream()
                .map(TenantId::new)
                .toList();
    }
}
