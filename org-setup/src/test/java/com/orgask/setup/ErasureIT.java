package com.orgask.setup;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.orgask.core.TenantId;
import com.orgask.core.Uuid7;
import com.orgask.persistence.TenantTransactions;
import com.orgask.setup.CharterHistory.Run;
import com.orgask.testsupport.TestInfrastructure;
import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** ADR-0036: what an old charter says can be erased. */
class ErasureIT {

    private static final Run MONDAY = new Run(OffsetDateTime.parse("2026-12-28T10:00:00+01:00"), "Maya");
    private static final Run TUESDAY = new Run(OffsetDateTime.parse("2026-12-29T10:00:00+01:00"), "Tom");
    private static final Words PHONE = new Words("0151 234");
    private static final String AGAIN = "If one of them has to go, run this again with it.";
    private static TenantTransactions transactions;

    private final Erasure erasure = new Erasure(transactions);
    private final TenantId tenant = TenantId.generate();
    private String today;
    private String clean;
    private String withPhone;

    @BeforeAll
    static void connect() {
        transactions = new TenantTransactions(TestInfrastructure.database().dataSource());
    }

    @BeforeEach
    void companies() {   // more than one, so that the name decides which one a file means
        company(TenantId.generate(), "Other");
        company(tenant, "Erasure " + tenant);
        today = transactions.inTenant(tenant, tx -> tx.sql("select now()").query(OffsetDateTime.class).single())
                .format(DateTimeFormatter.ofPattern("d MMM uuuu", Locale.ENGLISH));
        clean = """
                company: %s
                people:
                  zoe: { name: Zoë, email: zoe@acme.test }
                org:
                  title: CEO
                  held by: zoe
                  answers: strategy
                  reports:
                    - title: Support
                      held by: zoe
                      answers: returns
                """.formatted("Erasure " + tenant);
        withPhone = clean.replace("returns", "returns\n      knows: |\n        At night, ring 0151\n        234.");
    }

    @Test
    void everyOldCharterThatSaysItIsEmptied() {
        CharterHistory first = load(CharterHistory.EMPTY, clean.replace("returns", "returns, 0151 234"), MONDAY);
        CharterHistory second = load(first, withPhone, TUESDAY);
        CharterHistory now = load(second, clean, new Run(TUESDAY.at().plusHours(1), "Tom"));

        Erasure.Preview preview = erasure.preview(clean, PHONE, now);
        assertThat(preview.text()).isEqualTo("""
                These say it:

                  in the database
                    Support, version 1 of %1$s: returns, 0151 234
                    Support, version 2 of %1$s: At night, ring 0151 234.
                  in the history next to the file
                    Support, change 1 of 28 Dec 2026: returns, 0151 234
                    Support, change 2 of 29 Dec 2026: At night, ring 0151 234.

                All that each of them says goes, not only these words. The numbers and dates stay. Nobody can bring it back, and "restore" can't either.""".formatted(today));
        assertThat(versions()).as("a preview changes nothing").containsExactly("CEO 1 strategy", "Support 1 returns, 0151 234",
                "Support 2 returns\nKnows: At night, ring 0151\n234.", "Support 3 returns");

        assertThat(erasure.erase(clean, PHONE, preview.code(), now)).isEqualTo("Erased 2 texts in the database.");

        assertThat(versions()).containsExactly("CEO 1 strategy", "Support 1 ", "Support 2 ", "Support 3 returns");
        assertThat(rows("select v.spec::text || ' ' || c.number || ' ' || (v.erased_at is not null) from charter_versions v join charter_changes c on c.id = v.change_id "
                + "join nodes n on n.id = v.node_id where n.title = 'Support' order by v.version")).containsExactly("{} 1 true", "{} 2 true", "{\"answers\": \"returns\"} 3 false");
        assertThat(rows("select a.object_type || ' ' || n.title || ' ' || a.actor_kind || ' ' || a.details from audit_events a join nodes n on n.id = a.object_id "
                + "where a.action = 'charter.erased' order by a.id")).containsExactly(
                "node Support system {\"source\": \"org_file\", \"version\": \"1\"}", "node Support system {\"source\": \"org_file\", \"version\": \"2\"}");
        assertThat(everything()).noneMatch(row -> row.contains("0151"));
        assertThat(erasure.preview(clean, PHONE, now.without(PHONE)).text()).startsWith("Nothing old says this.");
    }

    @Test
    void theCharterInUseIsntTouched() {
        CharterHistory history = load(load(CharterHistory.EMPTY, withPhone, MONDAY), clean.replace("returns", "0151 234"), TUESDAY);

        assertRefused(clean.replace("returns", "0151 234"), history, "Support still says this in the file. Take it out there, and load the file with ./deploy/org.sh. Then run this again.");
        assertRefused(clean, history, "Support still says this in the running OrgAsk. Load the file first, with ./deploy/org.sh. Then run this again.");
        assertRefused(clean.replace("strategy", "0151 234").replace("returns", "0151 234"), history, "CEO, Support still say this in the file. ");
        assertThatThrownBy(() -> erasure.erase(clean, PHONE, "x", history)).isInstanceOf(OrgFileException.class).hasMessageContaining("still says this");
        assertThat(versions()).contains("Support 2 0151 234");
    }

    private void assertRefused(String yaml, CharterHistory history, String why) {
        assertThatThrownBy(() -> erasure.preview(yaml, PHONE, history)).isInstanceOf(OrgFileException.class).hasMessageContaining(why);
    }

    @Test
    void whyAndByWhomSomethingChangedIsErasedToo() {
        String more = clean.replace("returns", "returns, shifts");
        CharterHistory history = load(load(CharterHistory.EMPTY, clean, new Run(MONDAY.at(), "Ida Berg")), more, TUESDAY, "Ida's shifts: Support answers", "x");
        Words ida = new Words("ida");

        Erasure.Preview preview = erasure.preview(more, ida, history);
        assertThat(preview.text()).contains("""
                  in the database
                    who made change 1 of 28 Dec 2026: Ida Berg
                    why change 2 of 29 Dec 2026 was made: Ida's shifts: Support answers
                  in the history next to the file
                    who made change 1 of 28 Dec 2026: Ida Berg
                    why change 2 of 29 Dec 2026 was made: Ida's shifts: Support answers
                """);
        assertThat(erasure.erase(more, ida, preview.code(), history)).isEqualTo("Erased 2 texts in the database.");

        assertThat(rows("select number || ' ' || coalesce(made_by, '-') || ' ' || reasons::text from charter_changes order by number"))
                .containsExactly("1 - {\"first version\"}", "2 Tom {}");
        assertThat(rows("select object_type || ' ' || action || ' ' || details from audit_events where object_type = 'charter_change' order by id")).containsExactly(
                "charter_change charter_change.author_erased {\"change\": \"1\", \"source\": \"org_file\"}",
                "charter_change charter_change.reasons_erased {\"change\": \"2\", \"source\": \"org_file\"}");
        assertThat(versions()).as("the charters stay").containsExactly("CEO 1 strategy", "Support 1 returns", "Support 2 returns, shifts");

        load(history.without(ida), more.replace("strategy", "plans"), new Run(TUESDAY.at().plusHours(1), "Tom"));
        assertThat(rows("select number || ' ' || coalesce(made_by, '-') || ' ' || reasons::text from charter_changes order by number"))
                .as("loading the file again brings nothing back").containsExactly("1 - {\"first version\"}", "2 Tom {}", "3 Tom {\"edited by hand\"}");
        // Somebody else loads the file with a history from before. The charter comes back as a new one, but change 2 stays as it is
        OrgSetup setup = new OrgSetup(transactions);
        setup.apply(clean, setup.preview(clean, Optional.of(history)).code(), history);
        setup.apply(more, setup.preview(more, Optional.of(history)).code(), history);
        assertThat(rows("select number || ' ' || coalesce(made_by, '-') || ' ' || reasons::text || ' ' || (select count(*) from charter_versions where change_id = c.id) "
                + "from charter_changes c where number = 2")).containsExactly("2 Tom {} 2");
    }

    @Test
    void theLastCharterOfAPositionThatIsGoneIsOld() {
        CharterHistory history = load(CharterHistory.EMPTY, withPhone, MONDAY);
        String without = clean.substring(0, clean.indexOf("  reports:"));
        CharterHistory now = load(history, without, TUESDAY);

        erasure.erase(without, PHONE, erasure.preview(without, PHONE, now).code(), now);

        assertThat(versions()).containsExactly("CEO 1 strategy", "Support 1 ");
    }

    @Test
    void onlyWhatWasShownIsErased() {
        CharterHistory history = load(load(CharterHistory.EMPTY, withPhone, MONDAY), clean, TUESDAY);
        String code = erasure.preview(clean, PHONE, history).code();
        CharterHistory more = load(load(history, withPhone, new Run(TUESDAY.at().plusHours(1), "Tom")), clean, new Run(TUESDAY.at().plusHours(2), "Tom"));

        assertThatThrownBy(() -> erasure.erase(clean, PHONE, code, more)).isInstanceOf(OrgFileException.class).hasMessageContaining("look at the list again");
        assertThat(versions()).contains("Support 1 returns\nKnows: At night, ring 0151\n234.");
    }

    @Test
    void partsOfOtherWordsStayAndAreNamed() {
        CharterHistory history = load(load(CharterHistory.EMPTY, clean.replace("returns", "holidays, Friday, Idas Nummer"), MONDAY), clean.replace("returns", "Ida"), TUESDAY);
        CharterHistory now = load(history, clean.replace("returns", "holidays"), new Run(TUESDAY.at().plusHours(1), "Tom"));
        String yaml = clean.replace("returns", "holidays");

        Erasure.Preview preview = erasure.preview(yaml, new Words("Ida"), now);

        assertThat(preview.text()).contains("    Support, version 2 of " + today + ": Ida\n").doesNotContain("version 1", "version 3")
                .endsWith("\n\nOnly whole words count, so these stay: Friday, Idas, holidays. If one of them has to go, run this again with it.");
        assertThat(erasure.preview(yaml, new Words("Numm"), now).text()).startsWith("Nothing old says this.").endsWith("\n\nOnly whole words count, so these stay: Nummer. "
                + "If one of them has to go, run this again with it.");
        assertThat(erasure.preview(yaml, new Words("holiday"), now).code()).as("nor is the charter in use in the way").isEmpty();
        assertThat(erasure.preview(yaml, new Words("Ida"), CharterHistory.EMPTY).text()).as("the database alone").endsWith("so these stay: Friday, Idas, holidays. " + AGAIN);
        assertThat(erasure.preview(OrgFileReader.read(yaml), Optional.empty(), new Words("Ida"), now).text()).as("the history alone").endsWith("so these stay: Friday, Idas, holidays. " + AGAIN);
    }

    @Test
    void longerWordsInNamesAndReasonsAreNamedToo() {
        CharterHistory history = CharterHistory.EMPTY.withAssistant(OrgFileReader.read(clean).charters(), new Run(MONDAY.at(), "Frida"), List.of("Holidays: CEO answers"), List.of());

        assertThat(erasure.preview(OrgFileReader.read(clean), Optional.empty(), new Words("ida"), history).text()).endsWith("so these stay: Frida, Holidays. " + AGAIN);
        load(CharterHistory.EMPTY, clean, new Run(MONDAY.at(), "Frida"), "Holidays: CEO answers");
        assertThat(erasure.preview(clean, new Words("ida"), CharterHistory.EMPTY).text()).endsWith("so these stay: Frida, Holidays. " + AGAIN);

        CharterHistory many = CharterHistory.EMPTY.withEdits(OrgFileReader.read(clean.replace("returns", "ax bx cx dx ex fx gx hx ix jx kx lx")).charters(), MONDAY);
        assertThat(erasure.preview(OrgFileReader.read(clean), Optional.empty(), new Words("x"), many).text()).endsWith("so these stay: ax, bx, cx, dx, ex, fx, gx, hx, ix, jx and 2 more. " + AGAIN);
    }

    /** SQL can store what an org file never says. */
    @Test
    void theSourceAndOtherPartsOfACharterCount() {
        load(CharterHistory.EMPTY, clean, MONDAY);
        UUID support = transactions.inTenant(tenant, tx -> tx.sql("select id from nodes where title = 'Support'").query(UUID.class).single());
        version(support, 2, "{\"answer_style\": {\"lines\": [\"ring \\\"0151\\n234\\\"\"]}}", null, "x");
        version(support, 3, "{}", "knows: 0151 234", "x");
        version(support, 4, "{}", null, "0151 234");
        version(support, 5, "{}", null, "x");

        Erasure.Preview preview = erasure.preview(clean, PHONE, CharterHistory.EMPTY);

        assertThat(preview.text()).contains("    Support, version 2 of " + today + ": ring \"0151 234\"\n    Support, version 3 of " + today
                + ": knows: 0151 234\n    Support, version 4 of " + today + ": 0151 234\n\n").doesNotContain("version 1 ", "version 5", "history next to");
        assertThat(erasure.erase(clean, PHONE, preview.code(), CharterHistory.EMPTY)).isEqualTo("Erased 3 texts in the database.");
        assertThat(everything()).noneMatch(row -> row.contains("0151"));
    }

    @Test
    void nobodyElsesChartersAreFound() {
        CharterHistory history = load(CharterHistory.EMPTY, clean, MONDAY);
        UUID graph = Uuid7.generate();
        UUID node = Uuid7.generate();
        transactions.runInTenant(tenant, tx -> {
            tx.sql("insert into graphs (id, tenant_id, kind, name, owner_user_id, anchor_node_id) select ?, u.tenant_id, 'private', 'Mine', u.id, n.id "
                    + "from users u, nodes n where n.title = 'Support'").param(graph).update();
            tx.sql("insert into nodes (id, tenant_id, graph_id, title) values (?, ?, ?, 'Secret')").params(node, tenant.value(), graph).update();
        });
        version(node, 1, "{}", "0151 234", "x");
        version(node, 2, "{}", null, "x");
        transactions.runInTenant(tenant, tx -> tx.sql("insert into charter_changes (id, tenant_id, graph_id, number, made_at, made_by, how, reasons) "
                + "values (?, ?, ?, 1, now(), '0151 234', 'hand', array['0151 234'])").params(Uuid7.generate(), tenant.value(), graph).update());
        TenantId other = TenantId.generate();
        company(other, "Another " + other);

        // Whoever runs the command may not even learn that a private graph exists (ADR-0010)
        assertThat(erasure.preview(clean, PHONE, history)).isEqualTo(new Erasure.Preview(
                "Nothing old says this. Type it as it was written: \"0151 234\" doesn't find \"0151-234\".", ""));
        assertThatThrownBy(() -> erasure.erase(clean, PHONE, "", history)).isInstanceOf(OrgFileException.class);
        load(load(history, withPhone, TUESDAY), clean, new Run(TUESDAY.at().plusHours(1), "Tom"));
        assertThat(erasure.preview(clean.replace("Erasure " + tenant, "Another " + other), PHONE, CharterHistory.EMPTY).code()).as("another company").isEmpty();
    }

    @Test
    void beforeTheCompanyIsLoadedOnlyTheHistoryCanSayIt() {
        CharterHistory history = CharterHistory.EMPTY.withEdits(Map.of("Support", OrgFileReader.read(withPhone).charters().get("Support")), MONDAY)
                .withEdits(OrgFileReader.read(clean).charters(), TUESDAY);

        Erasure.Preview preview = erasure.preview(OrgFileReader.read(clean), Optional.empty(), PHONE, history);

        assertThat(preview.text()).contains("These say it:\n\n  in the history next to the file\n    Support, change 1 of 28 Dec 2026: At night, ring 0151 234.\n\n");
        assertThat(erasure.erase(OrgFileReader.read(clean), Optional.empty(), PHONE, preview.code(), history)).isEqualTo("Nothing in the database said it.");
    }

    private void version(UUID node, int version, String spec, String source, String summary) {
        transactions.runInTenant(tenant, tx -> tx.sql("insert into charter_versions (id, tenant_id, node_id, version, spec, source_text, summary) "
                + "values (?, ?, ?, ?, ?::jsonb, ?, ?)").params(Uuid7.generate(), tenant.value(), node, version, spec, source, summary).update());
    }

    /** As deploy/org.sh does it: the edit goes into the history first. */
    private static CharterHistory load(CharterHistory before, String yaml, Run run, String... why) {
        CharterHistory history = why.length == 0 ? before.withEdits(OrgFileReader.read(yaml).charters(), run)
                : before.withAssistant(OrgFileReader.read(yaml).charters(), run, List.of(why), List.of());
        OrgSetup setup = new OrgSetup(transactions);
        setup.apply(yaml, setup.preview(yaml, Optional.of(history)).code(), history);
        return history;
    }

    private static void company(TenantId id, String name) {
        transactions.runInTenant(id, tx -> tx.sql("insert into tenants (id, slug, name) values (?, ?, ?)").params(id.value(), "s-" + id, name).update());
    }

    private List<String> versions() {
        return rows("select n.title || ' ' || v.version || ' ' || v.summary from charter_versions v join nodes n on n.id = v.node_id order by n.title, v.version");
    }

    private List<String> rows(String sql) {
        return transactions.inTenant(tenant, tx -> tx.sql(sql).query(String.class).list());
    }

    private List<String> everything() {
        return Stream.of("nodes", "charter_versions", "charter_changes", "audit_events").flatMap(table -> rows("select t::text from " + table + " t").stream()).toList();
    }
}
