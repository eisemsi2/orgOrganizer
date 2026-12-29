package com.orgask.channel.slack;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.orgask.core.TenantId;
import com.orgask.persistence.TenantTransactions;
import com.orgask.testsupport.TestInfrastructure;
import org.junit.jupiter.api.Test;

/** #43: nobody has to look up the company's id, and Slack works as soon as there is a company. */
class OnlyCompanyIT {

    private final TenantTransactions transactions =
            new TenantTransactions(TestInfrastructure.newDatabase().dataSource());   // the shared one has many companies

    @Test
    void theOnlyCompanyIsFoundAsSoonAsItIsThere() {
        OnlyCompany company = new OnlyCompany(transactions);
        WorkspaceTenants tenants = WorkspaceTenants.single("T0ACME", company::find);

        assertThat(tenants.tenantFor("T0ACME")).as("no org file applied yet").isEmpty();
        assertThat(tenants.serves("T0ACME")).as("but its messages get a reply").isTrue();

        TenantId acme = create("Acme");
        assertThat(tenants.tenantFor("T0ACME")).as("without a restart").contains(acme);
        assertThat(tenants.tenantFor("T0OTHER")).isEmpty();
        assertThat(tenants.serves("T0OTHER")).isFalse();

        create("Other");
        assertThatThrownBy(() -> tenants.tenantFor("T0ACME")).as("never a guess").isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("ORGASK_SLACK_TENANT_ID").hasMessageContaining("more than one company")
                .hasMessageContaining("Acme (" + acme + ")");
        assertThat(tenants.tenantFor("T0OTHER")).as("still ignored").isEmpty();
    }

    private TenantId create(String name) {
        TenantId id = TenantId.generate();
        transactions.runInTenant(id, tx -> tx.sql("insert into tenants (id, slug, name) values (?, ?, ?)")
                .params(id.value(), "t-" + id, name).update());
        return id;
    }
}
