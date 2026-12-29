package com.orgask.app;

import static org.assertj.core.api.Assertions.assertThat;

import com.orgask.core.TenantId;
import com.orgask.persistence.TenantTransactions;
import com.orgask.testsupport.TestInfrastructure;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class OrgCommandIT {

    private final TestInfrastructure.Database database = TestInfrastructure.database();
    private final TenantTransactions transactions = new TenantTransactions(database.dataSource());
    private final TenantId tenant = TenantId.generate();
    private String file;
    private String printed;

    @BeforeEach
    void companies() {   // more than one, so that the name decides and other tests' companies aren't renamed
        company(TenantId.generate(), "Other");
        company(tenant, "Command " + tenant);
        file = """
                company: %s
                people:
                  zoe: { name: Zoë, email: zoe@acme.test }
                org:
                  title: CEO
                  held by: zoe
                  answers: strategy
                """.formatted("Command " + tenant);
    }

    @Test
    void previewThenApply() {
        assertThat(run(file, "org", "preview")).isZero();
        assertThat(printed).contains("+ Zoë (zoe@acme.test) joins").contains("Nothing has changed yet");
        String code = printed.lines().filter(line -> line.startsWith(OrgCommand.CODE)).findFirst().orElseThrow()
                .substring(OrgCommand.CODE.length());
        assertThat(people()).isEmpty();

        assertThat(run(file, "org", "apply", code)).isZero();
        assertThat(printed).startsWith("Applied 2 changes");
        assertThat(people()).containsExactly("Zoë");

        assertThat(run(file, "org", "preview")).isZero();
        assertThat(printed).startsWith("Nothing to change").doesNotContain(OrgCommand.CODE);
    }

    @Test
    void mistakesAreListedAndFail() {
        assertThat(run(file.replace("held by: zoe", "held by: bob"), "org", "preview")).isEqualTo(1);

        assertThat(printed).isEqualTo("Nothing was changed.\n  line 6: bob isn't one of the people\n");
    }

    @Test
    void anythingElseExplainsItself() {
        assertThat(run(file, "org")).isEqualTo(2);
        assertThat(printed).startsWith("Usage: org preview");
        assertThat(run(file, "org", "apply")).isEqualTo(2);
    }

    @Test
    void withoutADatabaseItSaysSoWithoutAStackTrace() {
        ByteArrayOutputStream out = new ByteArrayOutputStream();

        int exit = OrgCommand.run(List.of("org", "preview"), input(file), new PrintStream(out, true, StandardCharsets.UTF_8),
                "--spring.datasource.url=jdbc:postgresql://127.0.0.1:1/none", "--spring.datasource.hikari.connection-timeout=300");

        assertThat(exit).isEqualTo(1);
        assertThat(out.toString(StandardCharsets.UTF_8)).startsWith("Nothing was changed. The database").doesNotContain("\tat ");
    }

    private int run(String yaml, String... args) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        int exit = OrgCommand.run(List.of(args), input(yaml), new PrintStream(out, true, StandardCharsets.UTF_8),
                "--spring.datasource.url=" + database.jdbcUrl(), "--spring.datasource.username=" + database.username(),
                "--spring.datasource.password=" + database.password());
        printed = out.toString(StandardCharsets.UTF_8);
        return exit;
    }

    private static ByteArrayInputStream input(String text) {
        return new ByteArrayInputStream(text.getBytes(StandardCharsets.UTF_8));
    }

    private void company(TenantId id, String name) {
        transactions.runInTenant(id, tx -> tx.sql("insert into tenants (id, slug, name) values (?, ?, ?)")
                .params(id.value(), "c-" + id, name).update());
    }

    private List<String> people() {
        return transactions.inTenant(tenant, tx -> tx.sql("select display_name from users").query(String.class).list());
    }
}
