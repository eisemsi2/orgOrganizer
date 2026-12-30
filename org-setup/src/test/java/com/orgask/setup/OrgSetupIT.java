package com.orgask.setup;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.orgask.core.TenantId;
import com.orgask.core.Uuid7;
import com.orgask.graph.OrgGraphQueries;
import com.orgask.persistence.TenantTransactions;
import com.orgask.setup.CharterHistory.Run;
import com.orgask.testsupport.TestInfrastructure;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class OrgSetupIT {

    private static final Run MONDAY = new Run(OffsetDateTime.parse("2026-12-28T10:00:00+01:00"), "Maya");
    private static final Run TUESDAY = new Run(OffsetDateTime.parse("2026-12-29T10:00:00+01:00"), "Tom");
    private static final AtomicInteger COMPANIES = new AtomicInteger();
    private static TenantTransactions transactions;

    private OrgSetup setup;
    private String company;
    private String example;

    @BeforeAll
    static void connect() {
        transactions = new TenantTransactions(TestInfrastructure.database().dataSource());
    }

    @BeforeEach
    void aCompanyPerTest() throws Exception {
        setup = new OrgSetup(transactions);
        company = "Setup " + COMPANIES.incrementAndGet() + " " + Uuid7.generate().toString().substring(24);
        example = Files.readString(Path.of("../deploy/org.example.yaml")).replace("company: Acme", "company: " + company);
        // The database has several companies here, so the name decides which one a file means.
        for (int i = 0; i < 2; i++) {
            UUID id = Uuid7.generate();
            transactions.runInTenant(new TenantId(id), tx -> tx.sql("insert into tenants (id, slug, name) values (?, ?, ?)")
                    .params(id, "other-" + id, "Other " + id).update());
        }
        createCompany();
    }

    @Test
    void theExampleBecomesAnOrg() {
        apply(example);

        assertThat(rows("select coalesce(p.title, '-') || ' > ' || n.title || ' | ' || coalesce(u.email, 'nobody') || ' | ' "
                + "|| coalesce(b.kind || b.autonomy_level, 'human0') from nodes n left join nodes p on p.id = n.parent_id "
                + "left join node_assignments a on a.node_id = n.id and a.kind = 'holder' and a.ends_at is null "
                + "left join users u on u.id = a.user_id left join node_bindings b on b.node_id = n.id")).containsExactlyInAnyOrder(
                "- > CEO | maya@acme.test | human0",
                "CEO > VP Sales | sam@acme.test | human0",
                "CEO > VP Engineering | priya@acme.test | human0",
                "VP Engineering > Frontend lead | carol@acme.test | human0",
                "VP Engineering > Backend on-call | priya@acme.test | hybrid2");
        assertThat(rows("select base_url || ' ' || secret_ref || ' ' || default_model || ' ' || router_model || ' ' "
                + "|| api_style from llm_providers")).containsExactly(
                "https://api.meta.ai/v1 env:MODEL_API_KEY muse-spark-1.3 muse-ember-1.1 openai_compatible");
        assertThat(rows("select email from users where is_admin")).containsExactly("maya@acme.test");
        // What the parts are for (#46, #47), and what routers and agents read today.
        assertThat(rows("select spec::text from charter_versions v join nodes n on n.id = v.node_id where n.title = 'VP Engineering'"))
                .singleElement().asString().contains("\"leavesToOthers\": \"budget (CEO), prices (VP Sales)\"")
                .doesNotContain("knows");
        UUID bot = node("Backend on-call");
        String read = transactions.inTenant(tenant(), tx -> new OrgGraphQueries().charterSummary(tx, bot).orElseThrow());
        assertThat(read).startsWith("outages").contains("Knows: Primary this week is Alice");
    }

    @Test
    void theSameFileAgainChangesNothing() {
        apply(example);
        List<String> before = everything();

        assertThat(setup.preview(example).code()).isEmpty();
        assertThat(setup.preview(example).text()).contains("Nothing to change");
        setup.apply(example, "");

        assertThat(everything()).isEqualTo(before);
    }

    @Test
    void aPreviewChangesNothing() {
        List<String> before = everything();

        assertThat(setup.preview(example).text()).contains("+ VP Sales under CEO").contains("Nothing has changed yet");

        assertThat(everything()).isEqualTo(before);
    }

    @Test
    void onlyWhatWasShownIsApplied() {
        String code = setup.preview(example).code();
        apply(example.replace("prices, sales forecasts", "prices"));
        List<String> before = everything();

        assertThatThrownBy(() -> setup.apply(example, code)).isInstanceOf(OrgFileException.class)
                .hasMessageContaining("look at the preview again");
        assertThatThrownBy(() -> setup.apply(example, "")).isInstanceOf(OrgFileException.class);

        assertThat(everything()).isEqualTo(before);
    }

    @Test
    void aFileWithMistakesChangesNothing() {
        List<String> before = everything();

        assertThatThrownBy(() -> setup.preview(example.replace("held by: carol", "held by: dave")))
                .isInstanceOf(OrgFileException.class).hasMessageContaining("dave isn't one of the people");
        assertThatThrownBy(() -> setup.apply(example.replace("held by: carol", "held by: dave"), "x"))
                .isInstanceOf(OrgFileException.class);

        assertThat(everything()).isEqualTo(before);
    }

    @Test
    void aNewCharterIsANewVersion() {
        apply(example);
        apply(example.replace("the web app, accessibility, browser support", "the web app and the design system"));

        assertThat(rows("select v.version || ' ' || v.summary from charter_versions v join nodes n on n.id = v.node_id "
                + "where n.title = 'Frontend lead' order by v.version")).containsExactly(
                "1 the web app, accessibility, browser support", "2 the web app and the design system");
    }

    @Test
    void everyVersionPointsToTheChangeThatMadeIt() {
        CharterHistory first = history(CharterHistory.EMPTY, example, MONDAY);
        applyWith(first, example);
        String web = example.replace("the web app, accessibility, browser support", "the web app and the design system");
        CharterHistory second = first.withAssistant(OrgFileReader.read(web).charters(), TUESDAY, List.of("Design system: Frontend lead answers", "x"), List.of());
        applyWith(second, web);

        assertThat(rows("select n.title || ' ' || v.version || ' < ' || c.number || ' ' || c.made_by || ' ' || c.how || ' ' || c.made_at || ' ' "
                + "|| array_to_string(c.reasons, '; ') from charter_versions v join nodes n on n.id = v.node_id "
                + "join charter_changes c on c.id = v.change_id where n.title in ('Frontend lead', 'CEO') order by n.title, v.version")).containsExactly(
                "CEO 1 < 1 Maya hand " + shown(MONDAY) + " first version",
                "Frontend lead 1 < 1 Maya hand " + shown(MONDAY) + " first version",
                "Frontend lead 2 < 2 Tom assistant " + shown(TUESDAY) + " Design system: Frontend lead answers; x");
        assertThat(rows("select count(*)::text from charter_changes")).as("one change for all charters it made").containsExactly("2");
        assertThat(rows("select details::text from audit_events where action = 'charter.changed' and details ->> 'version' = '2'"))
                .singleElement().asString().contains("\"change\": \"2\"", "\"how\": \"assistant\"").doesNotContain("Tom", "Design");
    }

    @Test
    void aChangeThatIsLoadedInTwoStepsIsThereOnce() {
        apply(example);
        String both = example.replace("prices, sales forecasts", "prices").replace("the web app, accessibility, browser support", "the web app");
        CharterHistory history = history(history(CharterHistory.EMPTY, example, MONDAY), both, TUESDAY);

        applyWith(history, example.replace("prices, sales forecasts", "prices"));
        applyWith(history, both);

        assertThat(rows("select c.number || ' ' || count(*) from charter_versions v join charter_changes c on c.id = v.change_id group by c.number"))
                .containsExactly("2 2");
    }

    @Test
    void aRunThatGoesOnAfterItWasLoadedIsStillTheSameChange() {
        apply(example);
        CharterHistory before = history(CharterHistory.EMPTY, example, MONDAY);
        String half = example.replace("prices, sales forecasts", "prices");
        CharterHistory first = before.withAssistant(OrgFileReader.read(half).charters(), TUESDAY, List.of("Forecasts: CEO answers"), List.of());
        applyWith(first, half);
        String all = half.replace("the web app, accessibility, browser support", "the web app");
        applyWith(first.withAssistant(OrgFileReader.read(all).charters(), TUESDAY, List.of("Browsers: nobody"), List.of()), all);

        assertThat(rows("select number || ' ' || array_to_string(reasons, '; ') || ' ' || (select count(*) from charter_versions where change_id = c.id) "
                + "from charter_changes c")).containsExactly("2 Forecasts: CEO answers; Browsers: nobody 2");
    }

    @Test
    void whoeverIsErasedInTheFileIsntInTheDatabaseEither() {
        CharterHistory erased = history(CharterHistory.EMPTY, example, new Run(MONDAY.at(), ""));

        assertThat(setup.preview(example, Optional.of(erased)).text()).contains("change 1 by unknown, first version (5 charters)");
        applyWith(erased, example);

        assertThat(rows("select number || ' ' || (made_by is null) from charter_changes")).containsExactly("1 true");
    }

    @Test
    void withoutAChangeThatMadeItAVersionHasNone() {
        apply(example);
        CharterHistory history = history(CharterHistory.EMPTY, example, MONDAY);

        applyWith(history, example.replace("prices, sales forecasts", "prices"));

        assertThat(rows("select count(*)::text from charter_versions where change_id is not null")).containsExactly("0");
        assertThat(rows("select count(*)::text from charter_changes")).containsExactly("0");
        assertThat(rows("select details::text from audit_events where action = 'charter.changed' and details ->> 'version' = '2'"))
                .singleElement().asString().doesNotContain("change\"", "how");
    }

    @Test
    void aHistoryThatWasStartedAnewHasItsOwnChangeOne() {
        applyWith(history(CharterHistory.EMPTY, example, MONDAY), example);
        String web = example.replace("the web app, accessibility, browser support", "the web app");
        applyWith(history(CharterHistory.EMPTY, web, TUESDAY), web);

        assertThat(rows("select v.version || ' ' || c.number || ' ' || c.made_by from charter_versions v join nodes n on n.id = v.node_id "
                + "join charter_changes c on c.id = v.change_id where n.title = 'Frontend lead' order by v.version")).containsExactly("1 1 Maya", "2 1 Tom");
    }

    @Test
    void thePreviewSaysWhereNewChartersComeFrom() {
        applyWith(history(CharterHistory.EMPTY, example, MONDAY), example);
        String web = example.replace("the web app, accessibility, browser support", "the web app");
        CharterHistory second = history(CharterHistory.EMPTY, example, MONDAY).withAssistant(OrgFileReader.read(web).charters(), TUESDAY,
                List.of("Browsers: VP Engineering answers"), List.of());
        String edited = web.replace("prices, sales forecasts", "prices");

        OrgSetup.Preview preview = setup.preview(edited, Optional.of(second));

        assertThat(preview.text()).endsWith("""


                From the history:
                  change 2 by Tom, Browsers: VP Engineering answers (Frontend lead)

                Edited by hand, and in no change yet: VP Sales. If you apply this, that becomes change 3.""");
        assertThat(preview.editedByHand()).isTrue();
        assertThat(setup.preview(web, Optional.of(second)).editedByHand()).isFalse();
        assertThat(setup.preview(web, Optional.of(second)).text()).doesNotContain("by hand");
        assertThat(setup.preview(web, Optional.of(CharterHistory.EMPTY)).text())
                .endsWith("\n\nThere is no history of changes yet. If you apply this, it begins with the charters as they are now.");
        assertThat(setup.preview(web).text()).doesNotContain("history");
        assertThat(setup.preview(web).code()).as("what is recorded in between doesn't change what is applied").isEqualTo(setup.preview(web, Optional.of(second)).code());
    }

    @Test
    void whatIsLoadedAlreadyCanStillGoIntoTheHistory() {
        apply(example);

        OrgSetup.Preview none = setup.preview(example, Optional.of(CharterHistory.EMPTY));
        assertThat(none.text()).startsWith("Nothing to change").endsWith("\n\nThere is no history of changes yet.");
        assertThat(none.editedByHand()).isTrue();
        assertThat(none.code()).isEmpty();
        CharterHistory older = history(CharterHistory.EMPTY, example.replace("prices, sales forecasts", "prices"), MONDAY);
        assertThat(setup.preview(example, Optional.of(older)).text()).endsWith("\n\nEdited by hand, and in no change yet: VP Sales.");
        assertThat(setup.preview(example, Optional.of(history(CharterHistory.EMPTY, example, MONDAY))).text()).endsWith("what the file says.");
        assertThat(setup.preview(example).editedByHand()).isFalse();
    }

    @Test
    void aNewHolderTakesOverAtTheMomentTheOldOneStops() {
        apply(example);
        apply(example.replace("held by: carol", "held by: sam"));

        assertThat(rows("select u.email || ' ' || (a.ends_at is null) || ' ' || (a.ends_at is null or a.ends_at = "
                + "(select max(starts_at) from node_assignments where node_id = a.node_id)) from node_assignments a "
                + "join nodes n on n.id = a.node_id join users u on u.id = a.user_id where n.title = 'Frontend lead' "
                + "order by a.starts_at")).containsExactly("carol@acme.test false true", "sam@acme.test true true");
    }

    @Test
    void whoAndWhatIsGoneIsArchivedAndComesBackAsTheSamePerson() {
        apply(example);
        UUID carol = one("select id from users where email = 'carol@acme.test'");
        UUID lead = node("Frontend lead");
        String without = example.replaceAll("  carol:.*\n", "")
                .replace("        - title: Frontend lead\n          held by: carol\n"
                        + "          answers: the web app, accessibility, browser support\n", "");

        apply(without);

        assertThat(rows("select status from users where email = 'carol@acme.test'")).containsExactly("deactivated");
        assertThat(rows("select n.status || ' ' || (a.ends_at is not null) from nodes n join node_assignments a on a.node_id = n.id "
                + "where n.title = 'Frontend lead'")).containsExactly("archived true");

        apply(example);

        assertThat(one("select id from users where email = 'carol@acme.test' and status = 'active'")).isEqualTo(carol);
        assertThat(node("Frontend lead")).as("a removed position doesn't come back, a new one starts").isNotEqualTo(lead);
    }

    @Test
    void theReportsOfARemovedPositionCanStay() {
        apply(example);
        UUID bot = node("Backend on-call");
        String flat = """
                company: %s
                people:
                  maya: { name: Maya, email: maya@acme.test }
                org:
                  title: CEO
                  held by: maya
                  answers: strategy
                  reports:
                    - title: Backend on-call
                      answered by: agent
                      answers: outages
                """.formatted(company);

        apply(flat);

        assertThat(node("Backend on-call")).isEqualTo(bot);
        assertThat(rows("select title from nodes where status = 'active' order by title")).containsExactly("Backend on-call", "CEO");
        assertThat(rows("select base_url from llm_providers")).as("no model in the file: it stays").hasSize(1);
    }

    @Test
    void renamingKeepsThePositionAndThePerson() {
        apply(example);
        UUID lead = node("Frontend lead");
        UUID carol = one("select id from users where email = 'carol@acme.test'");

        apply(example.replace("title: Frontend lead", "title: Web lead\n          formerly: Frontend lead")
                .replace("email: carol@acme.test", "email: carol@acme.example, formerly: carol@acme.test"));

        assertThat(node("Web lead")).isEqualTo(lead);
        assertThat(one("select id from users where email = 'carol@acme.example'")).isEqualTo(carol);
        assertThat(rows("select count(*)::text from node_assignments where node_id = '" + lead + "'")).containsExactly("1");
        assertThat(rows("select count(*)::text from charter_versions where node_id = '" + lead + "'")).containsExactly("1");
    }

    @Test
    void aPositionCanMoveUnderItsFormerReport() {
        apply(example);
        String tree = example.substring(example.indexOf("    - title: VP Engineering"));
        String swapped = """
                    - title: Frontend lead
                      held by: carol
                      answers: the web app, accessibility, browser support
                      reports:
                        - title: VP Engineering
                          held by: priya
                          answers: delivery, architecture, on-call, hiring engineers
                          leaves to others: budget (CEO), prices (VP Sales)
                """;

        apply(example.replace(tree, swapped));

        assertThat(rows("select p.title || ' > ' || n.title from nodes n join nodes p on p.id = n.parent_id where n.status = 'active'"))
                .containsExactlyInAnyOrder("CEO > VP Sales", "CEO > Frontend lead", "Frontend lead > VP Engineering");
    }

    @Test
    void whatAFileCannotSayStays() {
        apply(example);
        UUID lead = node("Frontend lead");
        UUID bot = node("Backend on-call");
        UUID sam = one("select id from users where email = 'sam@acme.test'");
        UUID graph = one("select id from graphs");
        UUID secret = Uuid7.generate();
        UUID secretNode = Uuid7.generate();
        transactions.runInTenant(tenant(), tx -> {
            tx.sql("insert into node_assignments (id, tenant_id, node_id, user_id, kind, starts_at, ends_at) "
                    + "values (?, ?, ?, ?, 'delegate', now(), now() + interval '1 day')")
                    .params(Uuid7.generate(), tenant().value(), lead, sam).update();
            tx.sql("insert into consult_links (tenant_id, graph_id, target_node_id, source_node_id) values (?, ?, ?, ?)")
                    .params(tenant().value(), graph, lead, bot).update();
            tx.sql("update node_bindings set reasoning_effort = 'high' where node_id = ?").param(bot).update();
            tx.sql("insert into graphs (id, tenant_id, kind, name, owner_user_id, anchor_node_id) values (?, ?, 'private', ?, ?, ?)")
                    .params(secret, tenant().value(), "Quiet search", one("select id from users where email = 'carol@acme.test'"), lead)
                    .update();
            tx.sql("insert into nodes (id, tenant_id, graph_id, title) values (?, ?, ?, 'Successor')")
                    .params(secretNode, tenant().value(), secret).update();
        });

        assertThat(setup.preview(example).code()).isEmpty();
        OrgSetup.Preview preview = setup.preview(example.replace("answers: outages,", "answers: incidents,"));
        assertThat(preview.text()).doesNotContain("Successor").doesNotContain("Quiet");
        apply(example.replace("answers: outages,", "answers: incidents,"));

        assertThat(rows("select count(*)::text from consult_links")).containsExactly("1");
        assertThat(rows("select count(*)::text from node_assignments where kind = 'delegate' and ends_at > now()")).containsExactly("1");
        assertThat(rows("select reasoning_effort from node_bindings where reasoning_effort is not null")).containsExactly("high");
        assertThat(rows("select n.status || g.status from nodes n join graphs g on g.id = n.graph_id where g.kind = 'private'"))
                .containsExactly("activeactive");
    }

    @Test
    void everyChangeIsInTheAuditLogWithoutNamesOrTexts() {   // people can ask to be erased; the audit log can't change
        apply(example);

        assertThat(rows("select action || ' ' || count(*) from audit_events group by action order by action")).containsExactly(
                "charter.changed 5", "holder.changed 5", "model.changed 1", "node.answered_by 1",
                "node.created 5", "user.created 4");
        assertThat(rows("select distinct details::text from audit_events")).allSatisfy(details ->
                assertThat(details).contains("org_file").doesNotContain("acme.test").doesNotContain("Carol").doesNotContain("outages"));
    }

    @Test
    void anotherCompanyIsNeverTouched() {
        apply(example);
        List<String> before = everything();
        TenantId first = tenant();
        company = company + " B";
        createCompany();

        apply(example.replaceAll("company: .*", "company: " + company));

        assertThat(tenant()).isNotEqualTo(first);
        company = company.substring(0, company.length() - 2);
        assertThat(everything()).isEqualTo(before);
    }

    @Test
    void aCompanyThatIsNotInTheDatabaseIsAMistakeWhenThereAreSeveral() {
        assertThatThrownBy(() -> setup.preview(example.replaceAll("company: .*", "company: Nowhere")))
                .isInstanceOf(OrgFileException.class).hasMessageContaining("Nowhere");
    }

    @Test
    void theFirstFileCreatesTheOnlyCompany() {
        TenantTransactions empty = new TenantTransactions(TestInfrastructure.newDatabase().dataSource());
        OrgSetup first = new OrgSetup(empty);
        String late = example.replaceAll("company: .*", "company: Acme Inc");
        String lateCode = first.preview(late).code();

        OrgSetup.Preview preview = first.preview(example);
        String result = first.apply(example, preview.code());

        String id = empty.inTenant(TenantId.generate(), tx -> tx.sql("select id::text from tenants").query(String.class).single());
        assertThat(preview.text()).contains("+ the company " + company);
        assertThat(result).contains("If Slack is on, /orgask works now").doesNotContain(id);
        List<String> actions = empty.inTenant(TenantId.of(id), tx -> tx.sql(
                "select action from audit_events where action like 'company.%'").query(String.class).list());
        assertThat(actions).containsExactly("company.created");

        // Someone else saw the empty database too, and waited for the first one to finish.
        assertThatThrownBy(() -> first.apply(OrgFileReader.read(late), lateCode, Optional.empty()))
                .isInstanceOf(OrgFileException.class).hasMessageContaining("look at the preview again");
        List<String> companies = empty.inTenant(TenantId.generate(), tx -> tx.sql("select name from tenants")
                .query(String.class).list());
        assertThat(companies).containsExactly(company);
    }

    @Test
    void theCompanyIsTheOnlyOneThereOrANewOne() {
        TenantId acme = new TenantId(Uuid7.generate());

        assertThat(OrgSetup.companyFor("Acme", List.of())).isEmpty();
        assertThat(OrgSetup.companyFor("Acme Inc", List.of(new OrgSetup.Company(acme, "Acme")))).contains(acme);
    }

    @Test
    void twoCompaniesWithTheSameNameAreNotGuessedApart() {
        List<OrgSetup.Company> twins = List.of(new OrgSetup.Company(TenantId.generate(), "Acme"),
                new OrgSetup.Company(TenantId.generate(), "Acme"));

        assertThatThrownBy(() -> OrgSetup.companyFor("Acme", twins)).isInstanceOf(OrgFileException.class)
                .hasMessageContaining("2 companies called Acme");
    }

    @Test
    void aPlannedHandOverStaysUntilSomebodyElseTakesOver() {
        apply(example);
        planHandOver("Frontend lead", "sam@acme.test");

        assertThat(setup.preview(example).code()).as("a file can't say it, so it stays").isEmpty();
        assertThat(setup.preview(example).text()).contains("Frontend lead goes to sam@acme.test on ");

        String file = example.replace("held by: carol", "held by: priya");
        assertThat(setup.preview(file).text()).contains("Frontend lead is now held by priya@acme.test (before: carol@acme.test)")
                .contains("the hand-over to sam@acme.test on ").contains(" is cancelled");
        apply(file);

        assertThat(rows("select u.email || ' ' || (a.ends_at is null) from node_assignments a join users u on u.id = a.user_id "
                + "join nodes n on n.id = a.node_id where n.title = 'Frontend lead' order by a.starts_at"))
                .containsExactly("carol@acme.test false", "priya@acme.test true");
    }

    @Test
    void nobodyKeepsAccessThroughARemovedPosition() {
        apply(example);
        planHandOver("Frontend lead", "sam@acme.test");
        delegate("Frontend lead", "sam@acme.test", "0 days");
        delegate("Frontend lead", "priya@acme.test", "5 days");
        String without = example.replace("        - title: Frontend lead\n          held by: carol\n"
                + "          answers: the web app, accessibility, browser support\n", "")
                .replaceAll("  carol:.*\n", "");

        String access = "select v.relation from authz_relationships v join nodes n on n.id = v.resource_id "
                + "where n.title = 'Frontend lead' and v.relation in ('holder', 'delegate')";
        assertThat(rows(access)).as("what SpiceDB is told").containsExactlyInAnyOrder("holder", "delegate");

        assertThat(setup.preview(without).text()).contains("- Frontend lead is removed; its history stays")
                .contains("no longer delegates: priya@acme.test, sam@acme.test").contains("the hand-over to sam@acme.test on ");
        apply(without);

        assertThat(rows("select a.kind || ' ' || (a.ends_at <= now()) from node_assignments a join nodes n on n.id = a.node_id "
                + "where n.title = 'Frontend lead' order by a.kind")).containsExactly("delegate true", "holder true");
        assertThat(rows(access)).isEmpty();
    }

    @Test
    void anAutonomyLevelThatTheWordsDoNotMeanIsAChange() {
        apply(example);
        assertThat(rows("select kind || autonomy_level from node_bindings")).containsExactly("hybrid2");
        transactions.runInTenant(tenant(), tx -> tx.sql("update node_bindings set autonomy_level = 0").update());

        assertThat(setup.preview(example).text()).contains(
                "~ Backend on-call is now answered by agent and person (before: agent and person at autonomy level 0)");
        apply(example);

        assertThat(rows("select kind || autonomy_level from node_bindings")).containsExactly("hybrid2");
    }

    @Test
    void aModelWithAnotherApiIsAChange() {
        apply(example);
        transactions.runInTenant(tenant(), tx -> tx.sql("update llm_providers set api_style = 'anthropic'").update());

        assertThat(setup.preview(example).text()).contains("~ the model is now at https://api.meta.ai/v1")
                .contains("with the API style anthropic");
        apply(example);

        assertThat(rows("select api_style from llm_providers")).containsExactly("openai_compatible");
    }

    /** The holder stays for two more days, and then it's somebody else's. */
    private void planHandOver(String title, String email) {
        UUID node = node(title);
        transactions.runInTenant(tenant(), tx -> {
            tx.sql("update node_assignments set ends_at = now() + interval '2 days' where node_id = ? and kind = 'holder'")
                    .param(node).update();
            tx.sql("insert into node_assignments (id, tenant_id, node_id, user_id, kind, starts_at) "
                    + "select ?, tenant_id, ?, id, 'holder', now() + interval '2 days' from users where email = ?")
                    .params(Uuid7.generate(), node, email).update();
        });
    }

    private void delegate(String title, String email, String in) {
        UUID node = node(title);
        transactions.runInTenant(tenant(), tx -> tx.sql("insert into node_assignments (id, tenant_id, node_id, user_id, kind, "
                + "starts_at, ends_at) select ?, tenant_id, ?, id, 'delegate', now() + ?::interval, now() + interval '30 days' "
                + "from users where email = ?").params(Uuid7.generate(), node, in, email).update());
    }

    private void createCompany() {
        TenantId id = new TenantId(Uuid7.generate());
        transactions.runInTenant(id, tx -> tx.sql("insert into tenants (id, slug, name) values (?, ?, ?)")
                .params(id.value(), "s-" + id, company).update());
    }

    private void apply(String yaml) {
        setup.apply(yaml, setup.preview(yaml).code());
    }

    private void applyWith(CharterHistory history, String yaml) {
        setup.apply(yaml, setup.preview(yaml, Optional.of(history)).code(), history);
    }

    /** With what is new in this file as a change by hand. */
    private static CharterHistory history(CharterHistory before, String yaml, Run run) {
        return before.withEdits(OrgFileReader.read(yaml).charters(), run);
    }

    /** As the database writes it. */
    private String shown(Run run) {
        return rows("select '" + run.at() + "'::timestamptz::text").getFirst();
    }

    private TenantId tenant() {
        return new TenantId(transactions.inTenant(new TenantId(Uuid7.generate()),
                tx -> tx.sql("select id from tenants where name = ?").param(company).query(UUID.class).single()));
    }

    private UUID node(String title) {
        return one("select id from nodes where status = 'active' and title = '" + title + "'");
    }

    private UUID one(String sql) {
        return transactions.inTenant(tenant(), tx -> tx.sql(sql).query(UUID.class).single());
    }

    private List<String> rows(String sql) {
        return transactions.inTenant(tenant(), tx -> tx.sql(sql).query(String.class).list());
    }

    /** Every row of this company that a file could change, and the audit log. */
    private List<String> everything() {
        return List.of("users", "graphs", "nodes", "node_assignments", "node_bindings", "charter_versions", "charter_changes", "llm_providers",
                "audit_events").stream().flatMap(table -> rows("select t::text from " + table + " t order by 1").stream()).toList();
    }
}
