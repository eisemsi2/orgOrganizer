package com.orgask.channel.slack;

import com.orgask.core.TenantId;
import com.orgask.persistence.TenantTransactions;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * The company whose people use this Slack workspace (ADR-0020): the one in the settings, else the only one in the
 * database (ADR-0027 §11), so that nobody has to look up its id. It's read each time: on a first start there is none yet,
 * and Slack has to work as soon as the org file is applied.
 */
public final class ServedCompany implements Supplier<Optional<TenantId>> {

    private record Company(UUID id, String name) {}

    private final TenantTransactions transactions;

    private final Optional<TenantId> configured;

    /** @param configured {@code orgask.slack.tenant-id}, only needed if the database has several companies */
    public ServedCompany(TenantTransactions transactions, Optional<TenantId> configured) {
        this.transactions = Objects.requireNonNull(transactions, "transactions");
        this.configured = Objects.requireNonNull(configured, "configured");
    }

    /**
     * @return empty if there is no company yet
     * @throws IllegalStateException if it's unclear which one: this is never guessed
     */
    @Override
    public Optional<TenantId> get() {
        if (configured.isPresent()) {
            requireThere(configured.get());
            return configured;
        }
        // Tenants have no row-level security (V7), so any tenant's transaction can list them.
        List<Company> companies = transactions.inTenant(TenantId.generate(), tx -> tx.sql(
                        "select id, name from tenants order by created_at, id limit 10")
                .query((rs, row) -> new Company(rs.getObject("id", UUID.class), rs.getString("name"))).list());
        if (companies.size() > 1) {
            throw new IllegalStateException("The database has more than one company. Set ORGASK_SLACK_TENANT_ID to the id of "
                    + "the one that uses this Slack workspace: " + String.join(", ",
                            companies.stream().map(company -> company.name() + " (" + company.id() + ")").toList()));
        }
        return companies.stream().map(company -> new TenantId(company.id())).findFirst();
    }

    private void requireThere(TenantId company) {
        if (transactions.inTenant(company, tx -> tx.sql("select id from tenants where id = ?").param(company.value())
                .query(UUID.class).optional()).isEmpty()) {
            throw new IllegalStateException("ORGASK_SLACK_TENANT_ID is " + company + ", but the database has no such company. "
                    + "Leave the setting out to use the only company there is");
        }
    }
}
