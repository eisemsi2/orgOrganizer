package com.orgask.app;

import static org.assertj.core.api.Assertions.assertThat;

import com.orgask.authz.AuthzSchema;
import com.orgask.authz.spicedb.SpiceDbClient;
import com.orgask.authz.sync.AuthzOutboxRelay;
import com.orgask.channel.slack.SlackApi;
import com.orgask.channel.slack.SlackException;
import com.orgask.channel.slack.SlackSetup;
import com.orgask.channel.slack.SlackToken;
import com.orgask.channel.slack.SlackUser;
import com.orgask.channel.slack.SlackWorkspace;
import com.orgask.core.TenantId;
import com.orgask.llm.LlmClient;
import com.orgask.llm.LlmException;
import com.orgask.llm.LlmRequest;
import com.orgask.llm.LlmResult;
import com.orgask.llm.TokenUsage;
import com.orgask.orchestration.workflow.WorkflowServer;
import com.orgask.persistence.TenantTransactions;
import com.orgask.setup.OrgSetup;
import com.orgask.testsupport.TestInfrastructure;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.simple.JdbcClient;

/** The setup check (ADR-0038) with a real database and SpiceDB. Temporal, the model and Slack are stand-ins. */
class CheckCommandIT {

    private static final String ACME = """
            company: Acme
            people:
              zoe: { name: Zoë, email: zoe@acme.test }
              max: { name: Max, email: max@acme.test }
            model:
              url: https://llm.acme.test/v1
              key: env:MODEL_API_KEY
              agents: big-model
              routing: small-model
            org:
              title: CEO
              held by: zoe
              answers: strategy
              reports:
                - title: Kitchen
                  held by: max
                  answers: bread
                - title: Support
                  answered by: agent
                  answers: refunds
            """;

    private TestInfrastructure.Database database = TestInfrastructure.newDatabase();
    private final TenantTransactions transactions = new TenantTransactions(database.dataSource());
    private final Map<String, String> environment = new HashMap<>(Map.of("MODEL_API_KEY", "sk-secret", "SLACK_BOT_TOKEN", "xoxb-secret",
            "SLACK_APP_TOKEN", "xapp-secret"));
    private final Map<String, String> settings = new HashMap<>(Map.of("orgask.slack.enabled", "true"));
    private final List<LlmRequest> asked = new ArrayList<>();
    private final Map<String, LlmException> fails = new HashMap<>();
    private final Map<String, SlackUser> members = new HashMap<>(Map.of("zoe@acme.test", member("U1", "zoe@acme.test"), "max@acme.test", member("U2", "max@acme.test")));
    private WorkflowServer.State questions = WorkflowServer.State.WORKING;
    private List<String> missingScopes = List.of();
    private RuntimeException botFails;
    private RuntimeException appFails;
    private RuntimeException lookupFails;
    private String printed;

    // ------------------------------------------------------------------ everything is there

    @Test
    void oneLineForEachItem() {
        load(ACME);
        onPause = () -> {
            throw new AssertionError("nothing to wait for");
        };

        assertThat(check()).isZero();

        assertThat(printed).isEqualTo("""
                ok     Database     its tables are complete
                ok     Permissions  SpiceDB knows your org
                ok     Questions    OrgAsk is working on them
                ok     Your org     Acme: 3 positions
                ok     Model        small-model and big-model answer at llm.acme.test
                ok     Slack        the workspace Acme, and both tokens may do what they have to
                ok     People       Slack knows both people who hold a position

                Nothing is missing.
                """);
    }

    @Test
    void itNeverPrintsASecretAndTellsTheModelNothing() {
        load(ACME);
        check();
        String all = printed;
        for (String broken : List.of("SLACK_BOT_TOKEN", "SLACK_APP_TOKEN", "MODEL_API_KEY")) {
            botFails = new SlackException(SlackException.Kind.PERMANENT, "slack auth.test: invalid_auth");
            fails.put("small-model", new LlmException(LlmException.Kind.PERMANENT, "model call failed: HTTP 401", 401));
            check();
            all += printed;
            environment.remove(broken);
            check();
            all += printed;
        }

        assertThat(all).doesNotContain("secret").contains("SLACK_BOT_TOKEN", "SLACK_APP_TOKEN", "MODEL_API_KEY");
        assertThat(asked).isNotEmpty().allSatisfy(request -> assertThat(request.instructions() + request.input()).doesNotContain("Acme", "Zoë", "strategy", "bread"));
    }

    @Test
    void itChangesNothing() {
        load(ACME);
        String before = counts();
        check();
        assertThat(counts()).isEqualTo(before);
    }

    // ------------------------------------------------------------------ database

    @Test
    void withoutADatabaseItStillChecksWhatItCan() {
        settings.put("spring.datasource.url", "jdbc:postgresql://localhost:1/orgask");

        assertThat(check()).isEqualTo(1);

        assertThat(lines()).contains("WRONG  Database     can't be reached at localhost:1",
                "ok     Slack        the workspace Acme, and both tokens may do what they have to",
                "?      Your org     can't be checked without the database", "?      Model        can't be checked without the database",
                "?      People       can't be checked without the database");
        assertThat(printed).endsWith("\n1 thing is wrong, and 3 couldn't be checked.\n");
    }

    @Test
    void theTablesHaveToFitThisVersion() {
        load(ACME);
        jdbc().sql("delete from flyway_schema_history where installed_rank = (select max(installed_rank) from flyway_schema_history)").update();
        assertThat(check()).isEqualTo(1);
        assertThat(line("Database")).isEqualTo("WRONG  Database     isn't up to date: 1 step is missing");
        assertThat(printed).contains("To fix it: OrgAsk does that when it starts: docker compose restart orgask");

        jdbc().sql("""
                insert into flyway_schema_history (installed_rank, version, description, type, script, checksum, installed_by, execution_time, success)
                select 900, '900', 'later', 'SQL', 'V900__later.sql', 1, 'x', 1, true""").update();
        check();
        assertThat(line("Database")).isEqualTo("WRONG  Database     was used by a newer OrgAsk than this one");
    }

    /** OrgAsk refuses to start then, so this can't be "ok". */
    @Test
    void aStepThatWasChangedAfterwardsIsFound() {
        load(ACME);
        jdbc().sql("update flyway_schema_history set checksum = checksum + 1 where version = '3'").update();

        assertThat(check()).isEqualTo(1);

        assertThat(line("Database")).isEqualTo("WRONG  Database     was set up by another version than this one: step 3 is different");
    }

    @Test
    void anEmptyDatabaseIsNotReadyYet() {
        jdbc().sql("drop schema public cascade").update();
        jdbc().sql("create schema public").update();

        assertThat(check()).isEqualTo(1);

        assertThat(line("Database")).startsWith("WRONG  Database     isn't up to date: ");
        assertThat(line("Your org")).isEqualTo("?      Your org     can't be checked without the database");
    }

    @Test
    void whoeverTheDatabaseRefuses() {
        settings.put("spring.datasource.username", "nobody");
        assertThat(check()).isEqualTo(1);
        assertThat(line("Database")).isEqualTo("WRONG  Database     refuses the user nobody with the password in ORGASK_DB_PASSWORD");

        settings.remove("spring.datasource.username");
        settings.put("spring.datasource.url", database.jdbcUrl() + "_gone");
        check();
        assertThat(line("Database")).isEqualTo("WRONG  Database     the server is there, but it has no such database");
    }

    @Test
    void aSuperuserSeesEveryCompany() {
        load(ACME);
        TestInfrastructure.Database usual = database;
        database = TestInfrastructure.asSuperuser(usual);
        JdbcClient admin = jdbc();
        String role = "check_" + UUID.randomUUID().toString().replace("-", "");
        for (String power : List.of("superuser nobypassrls", "nosuperuser bypassrls")) {
            admin.sql("create role " + role + " login password 'x' " + power + " in role " + usual.username()).update();
            try {
                database = new TestInfrastructure.Database(usual.jdbcUrl(), role, "x");

                assertThat(check()).isEqualTo(1);

                assertThat(line("Database")).as(power).contains("can bypass the wall between companies");
            } finally {
                admin.sql("drop role " + role).update();
            }
        }
    }

    // ------------------------------------------------------------------ permissions and questions

    @Test
    void spiceDbHasToKnowTheOrg() {
        load(ACME, false);
        assertThat(check()).isEqualTo(1);
        assertThat(line("Permissions")).isEqualTo("WRONG  Permissions  SpiceDB hasn't heard of the latest changes to your org");
        assertThat(printed).contains("docker compose logs orgask");

        jdbcIn("Acme", "update authz_outbox set processed_at = now()");   // as if SpiceDB had lost what it was told
        check();
        assertThat(line("Permissions")).isEqualTo("WRONG  Permissions  SpiceDB knows something else about your org than the database");
        assertThat(printed).contains("To fix it: docker compose exec -T postgres psql -U postgres orgask < deploy/refill-permissions.sql");

        settings.put("orgask.spicedb.preshared-key", "another");
        check();
        assertThat(line("Permissions")).isEqualTo("WRONG  Permissions  SpiceDB refuses the key in ORGASK_SPICEDB_KEY");
        settings.put("orgask.spicedb.endpoint", "localhost:1");
        check();
        assertThat(line("Permissions")).isEqualTo("WRONG  Permissions  SpiceDB can't be reached at localhost:1");
    }

    @Test
    void afterAChangeSpiceDbGetsAMoment() {
        load(ACME, false);
        onPause = this::sync;

        assertThat(check()).isZero();
    }

    @Test
    void temporalGetsAMomentAfterItsStart() {
        load(ACME);
        for (WorkflowServer.State atFirst : List.of(WorkflowServer.State.UNREACHABLE, WorkflowServer.State.STARTING, WorkflowServer.State.NOBODY_WORKS)) {
            questions = atFirst;
            onPause = () -> questions = WorkflowServer.State.WORKING;
            assertThat(check()).as(atFirst.name()).isZero();
        }
        List<String> pauses = new ArrayList<>();
        onPause = () -> pauses.add("");
        check("stopped");
        questions = WorkflowServer.State.NOBODY_WORKS;
        check("stopped");
        assertThat(pauses).as("without an OrgAsk, nobody will begin to work").isEmpty();
        questions = WorkflowServer.State.UNREACHABLE;
        check();
        assertThat(pauses).as("it gives up").hasSize(2);
    }

    @Test
    void somebodyHasToWorkOnQuestions() {
        load(ACME);
        questions = WorkflowServer.State.NOBODY_WORKS;
        assertThat(check()).isEqualTo(1);
        assertThat(line("Questions")).isEqualTo("WRONG  Questions    nobody works on them");
        assertThat(printed).as("up -d wouldn't restart one that's running").contains("To fix it: docker compose restart orgask");
        questions = WorkflowServer.State.STARTING;
        check();
        assertThat(line("Questions")).isEqualTo("?      Questions    Temporal has only just started and can't say. They wait until then. Try again in a minute");
        questions = WorkflowServer.State.NO_NAMESPACE;
        check();
        assertThat(line("Questions")).isEqualTo("WRONG  Questions    Temporal has no namespace \"default\"");
        questions = WorkflowServer.State.UNREACHABLE;
        check();
        assertThat(line("Questions")).startsWith("WRONG  Questions    Temporal can't be reached at ");
    }

    @Test
    void theScriptKnowsThatOrgAskIsNotRunning() {
        load(ACME);

        assertThat(check("stopped")).isEqualTo(1);

        assertThat(printed).startsWith("WRONG  OrgAsk       isn't running, or isn't ready yet\n").endsWith("\n1 thing is wrong.\n");
        for (WorkflowServer.State state : List.of(WorkflowServer.State.WORKING, WorkflowServer.State.NOBODY_WORKS)) {   // Temporal still remembers it for a while
            questions = state;
            check("stopped");
            assertThat(line("Questions")).isEqualTo("ok     Questions    Temporal keeps them until OrgAsk is running");
        }
    }

    // ------------------------------------------------------------------ org

    /** Whoever runs the check may not know that there is a private graph (FR-D2). */
    @Test
    void onlyPositionsOfTodayAndOfEverybodyCount() {
        load(ACME);
        jdbcIn("Acme", "update nodes set status = 'archived', archived_at = now() where title = 'Support'");
        jdbcIn("Acme", """
                with secret as (insert into graphs (id, tenant_id, kind, name, owner_user_id, anchor_node_id)
                    select gen_random_uuid(), n.tenant_id, 'private', 'Secret', u.id, n.id from nodes n join users u on u.display_name = 'Zoë' where n.title = 'CEO' returning id, tenant_id)
                insert into nodes (id, tenant_id, graph_id, title) select gen_random_uuid(), tenant_id, id, 'Secret plans' from secret""");

        jdbcIn("Acme", """
                insert into node_bindings (node_id, tenant_id, kind, llm_provider_id, model)
                select n.id, n.tenant_id, 'agent', p.id, 'Secret-model' from nodes n, llm_providers p where n.title = 'Secret plans'""");

        check();

        assertThat(line("Your org")).isEqualTo("ok     Your org     Acme: 2 positions");
        assertThat(printed).doesNotContain("Secret");
    }

    @Test
    void withoutAnOrgThatIsAllThereIsToSay() {
        assertThat(check()).isEqualTo(1);

        assertThat(line("Your org")).isEqualTo("WRONG  Your org     there is none yet");
        assertThat(printed).contains("To fix it: ./deploy/charters.sh org.yaml and then ./deploy/org.sh org.yaml");
        assertThat(lines()).contains("?      Model        can't be checked before there is an org", "?      People       can't be checked before there is an org");
        assertThat(asked).isEmpty();
    }

    @Test
    void severalCompaniesAreNamed() {
        load(ACME);
        load(ACME.replace("Acme", "Bakery").replace("small-model", "other-model"), false);
        check();
        assertThat(line("Permissions")).isEqualTo("WRONG  Permissions  Bakery: SpiceDB hasn't heard of the latest changes to your org");
        sync();
        settings.put("orgask.slack.tenant-id", tenant("Bakery").toString());

        assertThat(check()).isZero();

        assertThat(lines()).contains("ok     Your org     Acme: 3 positions", "ok     Your org     Bakery: 3 positions",
                "ok     Model        Acme: small-model and big-model answer at llm.acme.test",
                "ok     Model        Bakery: other-model and big-model answer at llm.acme.test");
        settings.remove("orgask.slack.tenant-id");
        assertThat(check()).isEqualTo(1);
        assertThat(line("People")).startsWith("WRONG  People       The database has more than one company. Set ORGASK_SLACK_TENANT_ID");
    }

    // ------------------------------------------------------------------ model

    @Test
    void eachModelIsAskedOnce() {
        load(ACME);
        check();
        assertThat(asked).extracting(LlmRequest::model).containsExactly("small-model", "big-model");
    }

    @Test
    void aPositionsOwnModelIsAskedToo() {
        load(ACME);
        jdbcIn("Acme", "update node_bindings set model = 'special-model' where node_id = (select id from nodes where title = 'Support')");
        check();
        assertThat(asked).extracting(LlmRequest::model).containsExactly("small-model", "big-model", "special-model");
        assertThat(line("Model")).isEqualTo("ok     Model        small-model, big-model and special-model answer at llm.acme.test");

        jdbcIn("Acme", "update nodes set status = 'archived', archived_at = now() where title = 'Support'");
        asked.clear();
        check();
        assertThat(asked).as("nobody asks that position any more").extracting(LlmRequest::model).containsExactly("small-model", "big-model");
    }

    @Test
    void eachProviderIsAskedForItsOwnModels() {
        load(ACME);
        jdbcIn("Acme", """
                insert into llm_providers (id, tenant_id, name, api_style, base_url, secret_ref)
                select gen_random_uuid(), tenants.id, more.name, 'openai_compatible', 'https://' || more.name || '.test', 'env:MODEL_API_KEY' from tenants, (values ('second'), ('unused')) as more(name)""");
        jdbcIn("Acme", "update node_bindings set model = 'own-model', llm_provider_id = (select id from llm_providers where name = 'second') where kind = 'agent'");
        jdbcIn("Acme", """
                insert into node_bindings (node_id, tenant_id, kind, llm_provider_id, model)
                select n.id, n.tenant_id, 'human', p.id, 'model-of-a-former-agent' from nodes n, llm_providers p where n.title = 'Kitchen' and p.name = 'unused'""");

        assertThat(check()).isZero();

        assertThat(lines()).filteredOn(line -> line.contains(" Model ")).containsExactly(
                "ok     Model        small-model and big-model answer at llm.acme.test", "ok     Model        own-model answers at second.test");
    }

    @Test
    void whatIsWrongWithTheModel() {
        load(ACME);
        assertThat(model("big-model", failure(404))).isEqualTo("WRONG  Model        llm.acme.test doesn't know big-model (HTTP 404)");
        assertThat(model("big-model", failure(400))).isEqualTo("WRONG  Model        llm.acme.test refuses what OrgAsk asks big-model (HTTP 400)");
        assertThat(model("small-model", failure(401))).isEqualTo("WRONG  Model        llm.acme.test refuses the key in MODEL_API_KEY (HTTP 401)");
        assertThat(asked).as("with another model, the key would be refused again").hasSize(1);
        assertThat(model("small-model", new LlmException(LlmException.Kind.TRANSIENT, "x", 429)))
                .isEqualTo("WRONG  Model        llm.acme.test says it's too much, or your credit is used up (HTTP 429)");
        assertThat(model("small-model", new LlmException(LlmException.Kind.TRANSIENT, "network")))
                .isEqualTo("WRONG  Model        llm.acme.test can't be reached");
        assertThat(model("small-model", new LlmException(LlmException.Kind.INVALID_OUTPUT, "not JSON")))
                .isEqualTo("WRONG  Model        small-model answers, but not in the form that OrgAsk asks for");
        for (Map<String, Object> other : List.of(Map.<String, Object>of("answer", "yes"), Map.<String, Object>of("working", "yes"))) {   // some servers ignore the schema
            answer = other;
            assertThat(model("none", null)).isEqualTo("WRONG  Model        small-model answers, but not in the form that OrgAsk asks for");
        }
        environment.remove("MODEL_API_KEY");
        assertThat(model("none", null)).isEqualTo("WRONG  Model        the key is missing: MODEL_API_KEY isn't set");
        assertThat(printed).contains("To fix it: put it into .env, then run docker compose up -d");
    }

    @Test
    void oneWrongModelDoesNotHideTheOther() {
        load(ACME);
        List<LlmException> ofThisModelOnly = List.of(failure(400), failure(404), failure(422), new LlmException(LlmException.Kind.INVALID_OUTPUT, "not JSON"));
        for (LlmException small : ofThisModelOnly) {
            fails.putAll(Map.of("small-model", small, "big-model", failure(404)));
            check();
            assertThat(lines()).as(small.getMessage()).filteredOn(line -> line.contains(" Model ")).hasSize(2).allMatch(line -> line.startsWith("WRONG"));
        }
        fails.remove("big-model");
        check();
        assertThat(lines()).filteredOn(line -> line.contains(" Model ")).hasSize(1);
    }

    @Test
    void oneModelForEverything() {
        load(ACME.replace("big-model", "small-model"));
        environment.put("MODEL_API_KEY", " ");
        check();
        assertThat(line("Model")).isEqualTo("WRONG  Model        the key is missing: MODEL_API_KEY isn't set");

        environment.put("MODEL_API_KEY", "sk-secret");
        check();
        assertThat(line("Model")).isEqualTo("ok     Model        small-model answers at llm.acme.test");
    }

    @Test
    void withoutAModelOrgAskUsesRules() {
        load(ACME.replaceAll("(?s)model:.*?org:", "org:").replace("answered by: agent", "held by: zoe"));

        assertThat(check()).isZero();

        assertThat(line("Model")).isEqualTo("note   Model        there is none, so OrgAsk chooses whom to ask by simple rules, and no agent can answer");
    }

    /** OrgAsk only takes env:NAME. Whoever puts the key itself there doesn't want to see it on the screen. */
    @Test
    void aKeyInPlaceOfItsNameIsNotPrinted() {
        load(ACME);
        for (String reference : List.of("sk-secret", "MODEL_API_KEY", "env:sk-secret")) {
            jdbcIn("Acme", "update llm_providers set secret_ref = '" + reference + "'");
            check();
            assertThat(line("Model")).as(reference).isEqualTo("WRONG  Model        key in org.yaml has to look like env:MODEL_API_KEY");
            assertThat(printed).doesNotContain("secret");
        }
        jdbcIn("Acme", "update llm_providers set secret_ref = 'env:MODEL_API_KEY'");
        for (String reference : List.of("xoxb-secret", "SLACK_BOT_TOKEN", "env:xoxb-secret")) {
            settings.put("orgask.slack.bot-token-ref", reference);
            check();
            assertThat(line("Slack")).as(reference).isEqualTo("WRONG  Slack        orgask.slack.bot-token-ref has to look like env:SLACK_BOT_TOKEN");
            assertThat(printed).doesNotContain("secret");
        }
    }

    // ------------------------------------------------------------------ Slack and people

    @Test
    void slackThatIsOffIsNoMistake() {
        load(ACME);
        settings.put("orgask.slack.enabled", "false");
        environment.keySet().removeIf(name -> name.startsWith("SLACK"));

        assertThat(check()).isZero();

        assertThat(printed).contains("""
                note   Slack        is off, so nobody gets a message about a question
                                    To change it: docs/try-it/slack.md says how to turn it on
                """);
        assertThat(printed).doesNotContain("People").endsWith("\nNothing is missing.\n");
    }

    @Test
    void bothTokensHaveToBeThereAndInTheirPlace() {
        load(ACME);
        environment.put("SLACK_BOT_TOKEN", "xapp-secret");
        environment.put("SLACK_APP_TOKEN", "xoxb-secret");
        assertThat(check()).isEqualTo(1);
        assertThat(lines()).contains("WRONG  Slack        SLACK_BOT_TOKEN has to begin with xoxb-", "WRONG  Slack        SLACK_APP_TOKEN has to begin with xapp-",
                "?      People       can't be checked without Slack");
        environment.clear();
        check();
        assertThat(lines()).contains("WRONG  Slack        SLACK_BOT_TOKEN isn't set", "WRONG  Slack        SLACK_APP_TOKEN isn't set");
    }

    @Test
    void whatSlackRefuses() {
        load(ACME);
        botFails = refused("slack auth.test: invalid_auth");
        appFails = refused("slack apps.connections.open: invalid_auth");
        assertThat(check()).isEqualTo(1);
        assertThat(lines()).contains("WRONG  Slack        refuses the token in SLACK_BOT_TOKEN (slack auth.test: invalid_auth)",
                "WRONG  Slack        refuses the token in SLACK_APP_TOKEN (slack apps.connections.open: invalid_auth)");
        botFails = new SlackException(SlackException.Kind.TRANSIENT, "slack auth.test: service_unavailable");
        check();
        assertThat(lines()).contains("WRONG  Slack        can't be reached, or has a problem (slack auth.test: service_unavailable)");
        botFails = null;
        missingScopes = List.of("users:read", "users:read.email");
        check();
        assertThat(lines()).contains("WRONG  Slack        your Slack app lacks the scopes users:read and users:read.email");
        assertThat(printed).contains("install the app again");
        appFails = null;
        missingScopes = List.of();
        settings.put("orgask.slack.workspace-id", "T0OTHER");
        check();
        assertThat(line("Slack")).contains("ORGASK_SLACK_WORKSPACE_ID");
    }

    @Test
    void whoWouldNeverHearAboutAQuestion() {
        load(ACME);
        members.remove("max@acme.test");
        members.put("zoe@acme.test", new SlackUser("U1", "T0ACME", Optional.of("zoe@acme.test"), false, false, true));

        assertThat(check()).isEqualTo(1);

        assertThat(lines()).contains("WRONG  People       Max (Kitchen) never hears about a question: nobody in Slack has the address max@acme.test",
                "WRONG  People       Zoë (CEO) never hears about a question: the Slack account with zoe@acme.test is a guest, a bot or deactivated");
        assertThat(printed).contains("To fix it: correct the address in org.yaml and load it with ./deploy/org.sh, or invite Max to Slack")
                .endsWith("\n2 things are wrong.\n");
    }

    @Test
    void anAccountThatStillBelongsToSomebodyElse() {
        load(ACME);
        jdbcIn("Acme", """
                insert into chat_identities (id, tenant_id, user_id, provider, workspace_id, external_user_id)
                select gen_random_uuid(), tenant_id, id, 'slack', 'T0ACME', 'U2' from users where display_name = 'Zoë'""");
        members.put("U2", member("U2", "zoe@acme.test"));

        assertThat(check()).isEqualTo(1);

        assertThat(lines()).contains("WRONG  People       Max (Kitchen) never hears about a question: the Slack account with max@acme.test still belongs to Zoë in OrgAsk",
                "                    To fix it: if that's out of date, docker compose exec postgres psql -U postgres orgask -c \"delete from chat_identities where external_user_id = 'U2'\". OrgAsk then links it to Max");
    }

    @Test
    void inASmallOrg() {
        load(ACME.replace("held by: max", "answered by: agent"));
        assertThat(check()).isZero();
        assertThat(line("People")).isEqualTo("ok     People       Slack knows the one person who holds a position");

        jdbcIn("Acme", "delete from node_assignments");
        sync();
        assertThat(check()).isZero();
        assertThat(line("People")).isEqualTo("note   People       nobody holds a position, so only agents answer");
    }

    @Test
    void slackThatStopsAnsweringIsNobodysMistake() {
        load(ACME);
        lookupFails = new SlackException(SlackException.Kind.TRANSIENT, "slack users.lookupByEmail: ratelimited");

        assertThat(check()).isEqualTo(1);

        assertThat(line("People")).isEqualTo("?      People       Slack stopped answering (slack users.lookupByEmail: ratelimited). Try again in a few minutes");
    }

    // ------------------------------------------------------------------ safety, and when the check itself fails

    @Test
    void trustingWhoeverCallsIsOnlyForATrial() {
        load(ACME);
        settings.put("orgask.security.dev-identity.enabled", "true");

        assertThat(check()).isEqualTo(1);

        assertThat(line("Safety")).isEqualTo("WRONG  Safety       whoever reaches OrgAsk's port can act as anybody (ORGASK_DEV_IDENTITY)");
    }

    @Test
    void anItemThatFailsDoesNotStopTheOthers() {
        load(ACME);
        botFails = new IllegalStateException("xoxb-secret");

        assertThat(check()).isEqualTo(1);

        assertThat(line("Slack")).isEqualTo("?      Slack        couldn't be checked (IllegalStateException)");
        assertThat(line("Model")).startsWith("ok ");
    }

    @Test
    void aDatabaseThatWontSayWhichCompaniesThereAre() {
        load(ACME);
        jdbc().sql("revoke select on tenants from current_user").update();

        assertThat(check()).isEqualTo(1);

        assertThat(lines()).anyMatch(line -> line.startsWith("?      Database     couldn't be checked ("))
                .contains("?      Your org     can't be checked without the database", "ok     Slack        the workspace Acme, and both tokens may do what they have to");
    }

    @Test
    void settingsThatCannotBeRead() {
        settings.put("orgask.slack.tenant-id", "xoxb-secret");   // in the wrong place

        assertThat(check()).isEqualTo(1);

        assertThat(line("Settings")).isEqualTo("WRONG  Settings     orgask.slack.tenant-id has to be a UUID, and isn't");
        assertThat(printed).doesNotContain("secret");

        settings.clear();
        settings.put("spring.datasource.url", "jdbc:nothing:secret");
        check();
        assertThat(line("Settings")).isEqualTo("WRONG  Settings     can't be read, probably ORGASK_DB_URL (DataSourceBeanCreationException)");
    }

    @Test
    void whatIsNotACommandIsNotUnderstood() {
        assertThat(check("everything")).isEqualTo(2);
        assertThat(CheckCommand.isMeant(new String[] {"check"})).isTrue();
        assertThat(CheckCommand.isMeant(new String[0])).isFalse();
    }

    // ------------------------------------------------------------------ helpers

    private Runnable onPause = () -> {};

    private int check(String... words) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        Map<String, String> all = new HashMap<>(Map.of("spring.datasource.url", database.jdbcUrl(), "spring.datasource.username", database.username(),
                "spring.datasource.password", database.password(), "orgask.spicedb.endpoint", TestInfrastructure.spiceDb().endpoint(),
                "orgask.spicedb.preshared-key", TestInfrastructure.spiceDb().presharedKey(), "orgask.spicedb.plaintext", "true"));
        all.putAll(settings);
        int exit = CheckCommand.run(Stream.concat(Stream.of("check"), Stream.of(words)).toList(), new PrintStream(out, true, StandardCharsets.UTF_8),
                new CheckCommand.Outside(environment::get, endpoint -> model(), slack(), (target, namespace) -> questions, time -> onPause.run()),
                all.entrySet().stream().map(one -> "--" + one.getKey() + "=" + one.getValue()).toArray(String[]::new));
        printed = out.toString(StandardCharsets.UTF_8);
        return exit;
    }

    private List<String> lines() {
        return printed.lines().toList();
    }

    private String line(String item) {
        return lines().stream().filter(line -> line.length() > 7 && line.substring(7).startsWith(item + " ")).findFirst().orElseThrow();
    }

    private String model(String name, LlmException failure) {
        asked.clear();
        fails.clear();
        if (failure != null) {
            fails.put(name, failure);
        }
        assertThat(check()).isEqualTo(1);
        return line("Model");
    }

    /** What the model answers to the check's question. */
    private Map<String, Object> answer = Map.of("working", true);

    private static LlmException failure(int status) {
        return new LlmException(LlmException.Kind.PERMANENT, "model call failed: HTTP " + status, status);
    }

    private static SlackException refused(String message) {
        return new SlackException(SlackException.Kind.PERMANENT, message);
    }

    private LlmClient model() {
        return request -> {
            asked.add(request);
            if (fails.containsKey(request.model())) {
                throw fails.get(request.model());
            }
            return new LlmResult(answer, request.model(), TokenUsage.NONE);
        };
    }

    private CheckCommand.SlackAccess slack() {
        return new CheckCommand.SlackAccess() {
            @Override
            public SlackSetup.Bot bot(SlackToken token) {
                if (botFails != null) {
                    throw botFails;
                }
                return new SlackSetup.Bot(new SlackWorkspace("T0ACME", "Acme"), missingScopes);
            }

            @Override
            public void connection(SlackToken token) {
                if (appFails != null) {
                    throw appFails;
                }
            }

            @Override
            public SlackApi api(SlackToken token) {
                return members();
            }
        };
    }

    /** Only looks people up, by address or id. Anything else would be a message or a change. */
    private SlackApi members() {
        return (SlackApi) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[] {SlackApi.class}, (proxy, method, arguments) -> {
            assertThat(method.getName()).isIn("userByEmail", "user");
            if (lookupFails != null) {
                throw lookupFails;
            }
            return Optional.ofNullable(members.get(arguments[0]));
        });
    }

    private static SlackUser member(String id, String email) {
        return new SlackUser(id, "T0ACME", Optional.of(email), false, false, false);
    }

    private void load(String yaml) {
        load(yaml, true);
    }

    private void load(String yaml, boolean synced) {
        String company = yaml.lines().findFirst().orElseThrow().substring("company: ".length());
        if (jdbc().sql("select count(*) from tenants").query(Integer.class).single() > 0) {   // a second one never comes from a file
            jdbc().sql("insert into tenants (id, slug, name) values (?, ?, ?)").params(TenantId.generate().value(), company.toLowerCase(Locale.ROOT), company).update();
        }
        OrgSetup setup = new OrgSetup(transactions);
        setup.apply(yaml, setup.preview(yaml).code());
        if (synced) {
            sync();
        }
    }

    private void sync() {
        try (SpiceDbClient spiceDb = SpiceDbClient.connect(TestInfrastructure.spiceDb().endpoint(), TestInfrastructure.spiceDb().presharedKey(), true, Duration.ofSeconds(10))) {
            spiceDb.ensureSchema(AuthzSchema.text());
            AuthzOutboxRelay relay = new AuthzOutboxRelay(transactions, spiceDb);
            transactions.tenantIds().forEach(tenant -> {
                while (relay.processPending(tenant, 100).outboxRows() > 0) { }
            });
        }
    }

    private TenantId tenant(String name) {
        return new TenantId(jdbc().sql("select id from tenants where name = ?").param(name).query(UUID.class).single());
    }

    private JdbcClient jdbc() {
        return JdbcClient.create(database.dataSource());
    }

    private void jdbcIn(String company, String sql) {
        transactions.inTenant(tenant(company), tx -> tx.sql(sql).update());
    }

    private String counts() {
        return transactions.inTenant(tenant("Acme"), tx -> tx.sql("""
                select concat_ws(' ', (select count(*) from chat_identities), (select count(*) from audit_events), (select count(*) from authz_outbox),
                                 (select count(*) from authz_outbox where processed_at is null), (select count(*) from cases), (select count(*) from nodes))""")
                .query(String.class).single());
    }
}
