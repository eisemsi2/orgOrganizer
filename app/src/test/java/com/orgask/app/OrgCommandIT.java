package com.orgask.app;

import static org.assertj.core.api.Assertions.assertThat;

import com.orgask.core.TenantId;
import com.orgask.persistence.TenantTransactions;
import com.orgask.testsupport.TestInfrastructure;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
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
    void theHistoryComesBeforeTheFileAndSaysWhereChartersComeFrom() {
        assertThat(recorded("", "preview")).isZero();
        assertThat(printed).contains("There is no history of changes yet.").contains("\n" + OrgCommand.EDITED + "\n");

        String history = edits("", file);
        assertThat(recorded(history, "preview")).isZero();
        assertThat(printed).contains("change 1 by Zoë, first version (CEO)").doesNotContain(OrgCommand.EDITED);
        String code = printed.lines().filter(line -> line.startsWith(OrgCommand.CODE)).findFirst().orElseThrow().substring(OrgCommand.CODE.length());
        assertThat(recorded(history, "apply", code)).isZero();

        assertThat(printed).startsWith("Applied 2 changes");
        List<String> origins = transactions.inTenant(tenant, tx -> tx.sql("select c.number || ' ' || c.made_by from charter_versions v "
                + "join charter_changes c on c.id = v.change_id").query(String.class).list());
        assertThat(origins).containsExactly("1 Zoë");
        assertThat(recorded(history, "preview")).isZero();
        assertThat(printed).startsWith("Nothing to change").doesNotContain(OrgCommand.EDITED);
    }

    @Test
    void eraseShowsWhatGoesAndThenErasesIt() {
        String clean = file;
        file = clean.replace("strategy", "strategy, Zoës Nummer 0151");
        String history = loaded("");
        file = clean;
        assertThat(recorded(history, "erase", base64("0151"))).isEqualTo(1);
        assertThat(printed).startsWith("Nothing was changed.\n  CEO still says this in the running OrgAsk.");
        history = loaded(history);

        assertThat(recorded(history, "erase", base64("zoës nummer"))).isZero();
        assertThat(printed).startsWith("These say it:\n\n  in the database\n    CEO, version 1 of ").contains("\n    CEO, change 1 of 30 Dec 2026: strategy, Zoës Nummer 0151\n");
        assertThat(summaries()).as("nothing has gone yet").containsExactly("strategy, Zoës Nummer 0151", "strategy");
        String code = printed.lines().filter(line -> line.startsWith(OrgCommand.CODE)).findFirst().orElseThrow().substring(OrgCommand.CODE.length());
        assertThat(recorded(history, "erase", base64("zoës nummer"), "wrong")).isEqualTo(1);
        assertThat(recorded(history, "erase", base64("zoës nummer"), code)).isZero();

        assertThat(printed).isEqualTo("Erased 1 text in the database.\n");
        assertThat(summaries()).containsExactly("", "strategy");
        assertThat(run(file, "org", "erase", base64("zoës nummer"))).as("without a history").isZero();
        assertThat(printed).startsWith("Nothing old says this.").doesNotContain(OrgCommand.CODE);
    }

    @Test
    void eraseNeedsWords() {
        for (String none : List.of(base64(" "), "%")) {
            assertThat(run(file, "org", "erase", none)).isEqualTo(2);
            assertThat(printed).startsWith("Usage: org preview");
        }
        assertThat(run(file, "org", "erase")).isEqualTo(2);
        assertThat(run(file, "org", "erase", "/w==")).isEqualTo(1);
        assertThat(printed).startsWith("Nothing was changed.\nYour lines aren't in UTF-8.");
    }

    /** Loads the file as deploy/org.sh does it, and returns the history after that. */
    private String loaded(String before) {
        String history = edits(before, file);
        recorded(history, "preview");
        String code = printed.lines().filter(line -> line.startsWith(OrgCommand.CODE)).findFirst().orElseThrow().substring(OrgCommand.CODE.length());
        assertThat(recorded(history, "apply", code)).isZero();
        return history;
    }

    private List<String> summaries() {
        return transactions.inTenant(tenant, tx -> tx.sql("select summary from charter_versions order by version").query(String.class).list());
    }

    private static String base64(String text) {
        return Base64.getEncoder().encodeToString(text.getBytes(StandardCharsets.UTF_8));
    }

    @Test
    void anUnreadableHistoryChangesNothing() {
        assertThat(recorded("<<<<<<< HEAD\n", "preview")).isEqualTo(1);
        assertThat(printed).startsWith("Nothing was changed.\nThe history can't be read.\n  line 1: ");
        assertThat(recorded("{}\n", "apply", "x")).isEqualTo(1);
        assertThat(people()).isEmpty();

        assertThat(run(file, "org", "--history", "many", "preview")).isEqualTo(2);
        assertThat(run(file, "org", "--history", "0")).isEqualTo(2);
        assertThat(printed).startsWith("Usage: org preview");
    }

    private int recorded(String history, String... args) {
        List<String> all = new ArrayList<>(List.of("org", "--history", String.valueOf(history.getBytes(StandardCharsets.UTF_8).length)));
        all.addAll(List.of(args));
        return run(history + file, all.toArray(String[]::new));
    }

    /** What deploy/org.sh does with an edit before it applies the file. */
    private static String edits(String history, String yaml) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ChartersCommand.run(List.of("charters", "--history", String.valueOf(history.getBytes(StandardCharsets.UTF_8).length), "2026-12-30T16:40:05+05:30",
                Base64.getEncoder().encodeToString("Zoë".getBytes(StandardCharsets.UTF_8)), "edits"), input(history + yaml),
                new PrintStream(out, true, StandardCharsets.UTF_8), System.err, name -> null, endpoint -> null);
        return out.toString(StandardCharsets.UTF_8);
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
