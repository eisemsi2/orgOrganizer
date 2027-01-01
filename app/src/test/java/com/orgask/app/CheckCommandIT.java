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
import com.orgask.orchestration.agents.ToolCallResult;
import com.orgask.orchestration.agents.ToolCredential;
import com.orgask.orchestration.agents.ToolGateway;
import com.orgask.orchestration.agents.ToolGatewayException;
import com.orgask.orchestration.agents.ToolServer;
import com.orgask.orchestration.agents.ToolSession;
import com.orgask.orchestration.agents.ToolSpec;
import com.orgask.orchestration.workflow.WorkflowServer;
import com.orgask.persistence.TenantTransactions;
import com.orgask.setup.OrgSetup;
import com.orgask.testsupport.TestInfrastructure;
import com.orgask.tools.mcp.McpToolGateway;
import com.sun.net.httpserver.HttpServer;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.lang.reflect.Proxy;
import java.net.InetSocketAddress;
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
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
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
                "?      People       can't be checked without the database",
                "?      Tools        can't be checked without the database");
        assertThat(printed).endsWith("\n1 thing is wrong, and 4 couldn't be checked.\n");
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

    // ------------------------------------------------------------------ the tools of agents

    /** Zoë holds Support, whose agent answers, and Max holds Kitchen, where the agent only drafts. */
    private static final String WITH_AGENTS = ACME.replace("answered by: agent", "held by: zoe\n      answered by: agent")
            .replace("held by: max\n", "held by: max\n      answered by: agent and person\n")
            .replace("  held by: zoe\n  answers: strategy", "  held by: zoe\n  answered by: agent\n  answers: strategy");

    @Test
    void toolsThatWorkAreOneLine() {
        givenTools();
        allow("Support", "GitHub", "zoe", "list_issues");
        assertThat(check()).as(printed).isZero();
        assertThat(line("Tools")).isEqualTo("ok     Tools        GitHub has every tool that 1 position may use");

        allow("Kitchen", "GitHub", "max", "list_issues");
        allow("Kitchen", "Jira", "max", "find");
        check();
        assertThat(line("Tools")).isEqualTo("ok     Tools        GitHub and Jira have every tool that 2 positions may use");
        assertThat(connected).as("each with the holder's own token, and as often as needed").containsExactlyInAnyOrder("GitHub zoe-secret", "GitHub max-secret", "Jira max-secret");
        assertThat(open).as("sessions left open").isZero();
    }

    @Test
    void whatAServerRefusesIsSaidOnceForAllPositions() {
        givenTools();
        allow("Support", "GitHub", "zoe", "list_issues");
        allow("CEO", "GitHub", "zoe", "list_issues");
        allow("Kitchen", "Jira", "max", "find");
        serverFails.put("GitHub", new ToolGatewayException(ToolGatewayException.Kind.AUTH, "tool server GitHub failed while connecting: AUTH"));

        assertThat(check()).isEqualTo(1);

        assertThat(tools()).containsExactly("WRONG  Tools        CEO and Support can't use GitHub: it refuses Zoë's token in ORGASK_TOOL_ZOE");
        assertThat(printed).contains("To fix it: get a new one from Zoë, put it into .env, then run docker compose up -d");
        assertThat(connected).containsExactlyInAnyOrder("GitHub zoe-secret", "Jira max-secret");

        for (RuntimeException broken : List.of(new ToolGatewayException(ToolGatewayException.Kind.UNAVAILABLE, "x"), new ToolGatewayException(ToolGatewayException.Kind.PROTOCOL, "x"),
                new IllegalStateException("zoe-secret"))) {
            serverFails.put("GitHub", broken);
            assertThat(check()).isEqualTo(1);
            assertThat(tools()).containsExactly("WRONG  Tools        CEO and Support can't use GitHub: nothing at github.test answers like a tool server");
            assertThat(printed).doesNotContain("secret", "own container");
        }
        jdbcIn("Acme", "update mcp_servers set endpoint = 'http://localhost:9000/mcp' where name = 'GitHub'");
        check();
        assertThat(tools()).containsExactly("WRONG  Tools        CEO and Support can't use GitHub: nothing at localhost:9000 answers like a tool server");
        assertThat(printed).contains("In Docker, localhost is OrgAsk's own container");
    }

    @Test
    void aTokenThatIsNotThere() {
        givenTools();
        allow("Support", "GitHub", "zoe", "list_issues");

        environment.remove("ORGASK_TOOL_ZOE");
        assertThat(check()).isEqualTo(1);
        assertThat(tools()).containsExactly("WRONG  Tools        Support can't use GitHub: Zoë's token is missing, ORGASK_TOOL_ZOE isn't set");
        environment.put("ORGASK_TOOL_ZOE", "zoe-secret");

        jdbcIn("Acme", "update user_credentials set expires_at = now() - interval '1 minute'");
        assertThat(check()).isEqualTo(1);
        assertThat(tools()).containsExactly("WRONG  Tools        Support can't use GitHub: Zoë's token has expired");

        jdbcIn("Acme", "update user_credentials set expires_at = now() + interval '1 day'");
        assertThat(check()).as("not yet").isZero();

        for (String other : List.of("env:MODEL_API_KEY", "ghp-secret")) {   // a reference that OrgAsk never reads, because it isn't meant for tools
            jdbcIn("Acme", "update user_credentials set secret_ref = '" + other + "' where user_id = (select id from users where email = 'zoe@acme.test')");
            connected.clear();
            assertThat(check()).isEqualTo(1);
            assertThat(tools()).containsExactly("WRONG  Tools        Support can't use GitHub: the name of Zoë's token has to begin with ORGASK_TOOL_");
            assertThat(printed).doesNotContain("secret");
            assertThat(connected).isEmpty();
        }

        jdbcIn("Acme", "delete from user_credentials");
        assertThat(check()).isEqualTo(1);
        assertThat(tools()).containsExactly("WRONG  Tools        Support can't use GitHub: OrgAsk has no token of Zoë");
    }

    /** That's the rule and not a mistake, so the check passes. */
    @Test
    void toolsStopWhenTheHolderChanges() {
        givenTools();
        allow("Support", "GitHub", "max", "list_issues");
        allow("Kitchen", "Jira", "max", "find");

        assertThat(check()).isZero();
        assertThat(tools()).containsExactly("note   Tools        Support can't use GitHub any more: Max allowed it, but isn't the holder now",
                "ok     Tools        Jira has every tool that 1 position may use");
        assertThat(printed).contains("To change it: whoever holds it now allows it again, with a token of their own");
        assertThat(connected).containsExactly("Jira max-secret");

        jdbcIn("Acme", "delete from node_assignments");   // nobody holds them
        check();
        assertThat(tools()).as("nobody holds them").hasSize(2).allMatch(line -> line.startsWith("note "));
    }

    @Test
    void aToolThatTheAgentNeverGets() {
        givenTools();
        allow("Support", "GitHub", "zoe", "list_issues,get_fil,search_code");
        jdbcIn("Acme", "update node_tools set allowed_scopes = '[{\"owner\": \"acme\", \"repo\": \"web\"}]'");

        assertThat(check()).isEqualTo(1);

        assertThat(tools()).containsExactly("WRONG  Tools        Support can't use get_fil: it isn't among GitHub's tools",
                "WRONG  Tools        Support can't use search_code: OrgAsk can't limit it to owner and repo");
    }

    @Test
    void aServerThatIsStoredInAWayNobodyCanUse() {
        givenTools();
        allow("Support", "GitHub", "zoe", "list_issues");
        for (String change : List.of("transport = 'stdio'", "transport = 'streamable_http', auth_kind = 'none'", "auth_kind = 'user_token', endpoint = 'http://github.test/mcp?key=secret'",
                "endpoint = 'not a url secret'")) {
            jdbcIn("Acme", "update mcp_servers set " + change + " where name = 'GitHub'");
            connected.clear();

            assertThat(check()).as(change).isEqualTo(1);

            assertThat(tools()).containsExactly("WRONG  Tools        Support can't use GitHub: it's registered in a way that OrgAsk can't use");
            assertThat(printed).doesNotContain("secret");
            assertThat(connected).isEmpty();
        }
    }

    /** Whoever runs the check may not know that there is a private graph (FR-D2). A person's position needs no tools. */
    @Test
    void onlyAgentsOfTodayAndOfEverybodyAreAsked() {
        givenTools();
        for (String position : List.of("Support", "Kitchen", "CEO")) {
            allow(position, "GitHub", position.equals("Kitchen") ? "max" : "zoe", "list_issues");
        }
        jdbcIn("Acme", "update nodes set status = 'archived', archived_at = now() where title = 'Support'");
        jdbcIn("Acme", """
                with secret as (insert into graphs (id, tenant_id, kind, name, owner_user_id, anchor_node_id)
                    select gen_random_uuid(), n.tenant_id, 'private', 'Secret', u.id, n.id from nodes n join users u on u.display_name = 'Zoë' where n.title = 'CEO' returning id, tenant_id)
                insert into nodes (id, tenant_id, graph_id, title) select gen_random_uuid(), tenant_id, id, 'Secret plans' from secret""");
        jdbcIn("Acme", """
                insert into node_bindings (node_id, tenant_id, kind, llm_provider_id, model, autonomy_level)
                select n.id, n.tenant_id, b.kind, b.llm_provider_id, b.model, b.autonomy_level from nodes n, node_bindings b join nodes s on s.id = b.node_id
                where n.title = 'Secret plans' and s.title = 'Support'""");
        jdbcIn("Acme", "insert into node_assignments (id, tenant_id, node_id, user_id, kind, starts_at) select gen_random_uuid(), n.tenant_id, n.id, u.id, 'holder', now() from nodes n, users u where n.title = 'Secret plans' and u.display_name = 'Zoë'");
        allow("Secret plans", "GitHub", "zoe", "list_issues");
        jdbcIn("Acme", "update node_bindings set kind = 'human', autonomy_level = 0 where node_id = (select id from nodes where title = 'CEO')");
        jdbcIn("Acme", "delete from node_tools where node_id = (select id from nodes where title = 'Kitchen')");

        check();

        assertThat(tools()).isEmpty();
        assertThat(printed).doesNotContain("Secret");
        assertThat(connected).isEmpty();
    }

    @Test
    void withSeveralCompaniesEveryLineSaysWhose() {
        givenTools();
        load(WITH_AGENTS.replace("Acme", "Bakery"));
        allow("Kitchen", "Jira", "max", "find");
        allow("Support", "GitHub", "zoe", "list_issues");
        check();
        assertThat(tools()).containsExactly("ok     Tools        Acme: GitHub and Jira have every tool that 2 positions may use");

        allow("CEO", "GitHub", "zoe", "list_isues,search_code");
        jdbcIn("Acme", "update node_tools set allowed_scopes = '[{\"repo\": \"web\"}]' where node_id = (select id from nodes where title = 'CEO')");
        allow("CEO", "Jira", "max", "find");
        serverFails.put("Jira", new ToolGatewayException(ToolGatewayException.Kind.AUTH, "x"));
        check();
        assertThat(tools()).hasSize(4).allMatch(line -> line.substring(20).startsWith("Acme: "));
    }

    @Test
    void toolsThatCannotBeLookedUpStopNothingElse() {
        load(ACME);
        jdbc().sql("revoke select on node_tools from current_user").update();
        settings.put("orgask.security.dev-identity.enabled", "true");

        assertThat(check()).isEqualTo(1);

        assertThat(line("Tools")).startsWith("?      Tools        couldn't be checked (");
        assertThat(line("Safety")).startsWith("WRONG ");
    }

    /** At level 0 the agent of "agent and person" never drafts, so it needs no tools. */
    @Test
    void anAgentThatNeverDraftsIsNotAsked() {
        givenTools();
        allow("Kitchen", "Jira", "max", "find");
        check();
        assertThat(connected).hasSize(1);
        jdbcIn("Acme", "update node_bindings set autonomy_level = 0 where kind = 'hybrid'");
        connected.clear();

        check();

        assertThat(tools()).isEmpty();
        assertThat(connected).isEmpty();
    }

    @Test
    void aHeaderWithoutAValueHidesNoOtherServer() {
        givenTools();
        allow("Support", "GitHub", "zoe", "list_issues");
        allow("Kitchen", "Jira", "max", "find");
        jdbcIn("Acme", "update mcp_servers set config = '{\"headers\": {\"X-Toolsets\": null}}' where name = 'GitHub'");

        check();

        assertThat(tools()).containsExactly("WRONG  Tools        Support can't use GitHub: it's registered in a way that OrgAsk can't use");
        assertThat(connected).containsExactly("Jira max-secret");
    }

    /** With the real client, which would log what it doesn't understand. */
    @Test
    @ExtendWith(OutputCaptureExtension.class)
    void nothingThatAServerSaysIsPrinted(CapturedOutput log) throws IOException {
        HttpServer page = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        page.createContext("/", exchange -> {
            byte[] text = "<h1>the server says</h1>".getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "text/the-server-says");
            exchange.sendResponseHeaders(200, text.length);
            exchange.getResponseBody().write(text);
            exchange.close();
        });
        page.start();
        try {
            givenTools();
            allow("Support", "GitHub", "zoe", "list_issues");
            jdbcIn("Acme", "update mcp_servers set endpoint = 'http://127.0.0.1:" + page.getAddress().getPort() + "/mcp' where name = 'GitHub'");
            gateway = new McpToolGateway();

            assertThat(check()).isEqualTo(1);

            assertThat(tools()).containsExactly("WRONG  Tools        Support can't use GitHub: nothing at 127.0.0.1:" + page.getAddress().getPort() + " answers like a tool server");
            assertThat(printed + log.getAll()).doesNotContain("server-says", "server says", "WARN");
        } finally {
            page.stop(0);
        }
    }

    private ToolGateway gateway = this::connect;
    private final List<String> connected = new ArrayList<>();
    private final Map<String, RuntimeException> serverFails = new HashMap<>();
    private int open;

    /** What the check gets for a server. It may only list the tools. */
    private ToolSession connect(ToolServer server, ToolCredential credential, Duration requestTimeout) {
        connected.add(server.name() + " " + credential.reveal());
        if (serverFails.containsKey(server.name())) {
            throw serverFails.get(server.name());
        }
        open++;
        return new ToolSession() {
            @Override
            public List<ToolSpec> tools() {
                Map<String, Object> repository = Map.of("properties", Map.of("owner", Map.of(), "repo", Map.of(), "state", Map.of()));
                return server.name().equals("Jira") ? List.of(new ToolSpec("find", "", Map.of()))
                        : List.of(new ToolSpec("list_issues", "", repository), new ToolSpec("search_code", "", Map.of("properties", Map.of("query", Map.of()))));
            }

            @Override
            public ToolCallResult call(String tool, Map<String, Object> arguments) {
                throw new AssertionError("the check reads nothing");
            }

            @Override
            public void close() {
                open--;
            }
        };
    }

    /** GitHub and Jira, and everybody's token for both. */
    private void givenTools() {
        load(WITH_AGENTS);
        environment.putAll(Map.of("ORGASK_TOOL_ZOE", "zoe-secret", "ORGASK_TOOL_MAX", "max-secret"));
        jdbcIn("Acme", """
                insert into mcp_servers (id, tenant_id, name, transport, endpoint, auth_kind)
                select gen_random_uuid(), t.id, s.name, 'streamable_http', 'https://' || lower(s.name) || '.test/mcp?key=x', 'user_token' from tenants t, (values ('GitHub'), ('Jira')) s (name)""");
        jdbcIn("Acme", """
                insert into user_credentials (tenant_id, user_id, mcp_server_id, secret_ref)
                select u.tenant_id, u.id, s.id, 'env:ORGASK_TOOL_' || upper(split_part(u.email, '@', 1)) from users u, mcp_servers s""");
    }

    private void allow(String position, String server, String person, String tools) {
        jdbcIn("Acme", """
                insert into node_tools (tenant_id, node_id, mcp_server_id, allowed_tools, label, granted_by)
                select n.tenant_id, n.id, s.id, '{%s}', 'internal', u.id from nodes n, mcp_servers s, users u where n.title = '%s' and s.name = '%s' and u.email = '%s@acme.test'"""
                .formatted(tools, position, server, person));
        connected.clear();
    }

    private List<String> tools() {
        return lines().stream().filter(line -> line.length() > 7 && line.substring(7).startsWith("Tools ")).toList();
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
                new CheckCommand.Outside(environment::get, endpoint -> model(), slack(), (target, namespace) -> questions, gateway, time -> onPause.run()),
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
