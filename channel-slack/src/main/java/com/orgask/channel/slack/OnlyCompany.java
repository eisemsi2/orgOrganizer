package com.orgask.channel.slack;

import com.orgask.core.TenantId;
import com.orgask.persistence.TenantTransactions;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * The one company of this installation (ADR-0020, ADR-0027 §11), so that nobody has to look up its id. It's read each
 * time: on a first start there is none yet, and Slack has to work as soon as the org file is applied.
 */
public final class OnlyCompany {

    private record Company(UUID id, String name) {}

    private final TenantTransactions transactions;

    public OnlyCompany(TenantTransactions transactions) {
        this.transactions = Objects.requireNonNull(transactions, "transactions");
    }

    /**
     * @return empty if there is no company yet
     * @throws IllegalStateException if there is more than one: which one this workspace belongs to is never guessed
     */
    public Optional<TenantId> find() {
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
}
