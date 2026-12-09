package io.github.eisemsi2.orgorganizer.persistence;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.eisemsi2.orgorganizer.core.SensitivityLabel;
import io.github.eisemsi2.orgorganizer.core.TenantId;
import io.github.eisemsi2.orgorganizer.core.UserId;
import io.github.eisemsi2.orgorganizer.testsupport.TestInfrastructure;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.simple.JdbcClient;

class TenantTransactionsIT {

    private static DataSource dataSource;
    private static TenantTransactions transactions;

    @BeforeAll
    static void setUp() {
        dataSource = TestInfrastructure.database().dataSource();
        transactions = new TenantTransactions(dataSource);
    }

    @Test
    void eachTransactionSeesOnlyItsTenant() {
        TenantId acme = createTenant("acme");
        TenantId globex = createTenant("globex");
        addUser(acme, "alice@acme.test");
        addUser(acme, "bob@acme.test");
        addUser(globex, "mallory@globex.test");

        assertThat(countUsers(acme)).isEqualTo(2);
        assertThat(countUsers(globex)).isEqualTo(1);
    }

    @Test
    void withoutTenantContextNothingIsVisible() {
        TenantId tenant = createTenant("ctx");
        addUser(tenant, "someone@ctx.test");

        long visible = JdbcClient.create(dataSource).sql("select count(*) from users").query(Long.class).single();
        assertThat(visible).isZero();
    }

    @Test
    void tenantContextDoesNotLeakIntoTheNextTransaction() {
        TenantId tenant = createTenant("leak");
        transactions.runInTenant(tenant, jdbc -> { });

        String setting = JdbcClient.create(dataSource)
                .sql("select coalesce(current_setting('app.tenant_id', true), '')")
                .query(String.class)
                .single();
        assertThat(setting).isEmpty();
    }

    @Test
    void labelOrderMatchesTheDatabase() {
        TenantId tenant = createTenant("labels");
        for (SensitivityLabel label : SensitivityLabel.values()) {
            int dbRank = transactions.inTenant(tenant, jdbc -> jdbc.sql("select label_rank(?)")
                    .param(label.dbValue()).query(Integer.class).single());
            assertThat(dbRank).as(label.name()).isEqualTo(label.rank());
        }
    }

    private static TenantId createTenant(String slugPrefix) {
        TenantId tenant = TenantId.generate();
        JdbcClient.create(dataSource)
                .sql("insert into tenants (id, slug, name) values (?, ?, ?)")
                .params(tenant.value(), slugPrefix + "-" + tenant.value().toString().substring(24), slugPrefix)
                .update();
        return tenant;
    }

    private static void addUser(TenantId tenant, String email) {
        transactions.runInTenant(tenant, jdbc -> jdbc
                .sql("insert into users (id, tenant_id, email, display_name) values (?, ?, ?, ?)")
                .params(UserId.generate().value(), tenant.value(), email, email)
                .update());
    }

    private static long countUsers(TenantId tenant) {
        return transactions.inTenant(tenant, jdbc -> jdbc.sql("select count(*) from users").query(Long.class).single());
    }
}
