package com.orgask.app;

import com.orgask.channel.slack.SlackInteractions;
import com.orgask.orchestration.notify.CaseResultNotifier;
import com.orgask.orchestration.notify.HumanTaskNotifier;
import com.orgask.orchestration.notify.LoggingCaseResultNotifier;
import com.orgask.orchestration.notify.LoggingHumanTaskNotifier;
import org.springframework.context.ApplicationContext;
import static org.assertj.core.api.Assertions.assertThat;

import com.orgask.authz.Authorizer;
import com.orgask.authz.Consistency;
import com.orgask.authz.ObjectRef;
import com.orgask.authz.SchemaManager;
import com.orgask.authz.SubjectRef;
import com.orgask.core.TenantId;
import com.orgask.core.Uuid7;
import com.orgask.persistence.TenantTransactions;
import com.orgask.testsupport.TestInfrastructure;
import io.temporal.testserver.TestServer;
import java.io.IOException;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import java.util.function.Supplier;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Boots the whole application against real Postgres and SpiceDB, and Temporal's test server listening on a
 * real port (so the production client and worker wiring is used, with real time).
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Timeout(60)
class ApplicationIT {

    private static int temporalPort;

    @BeforeAll
    static void requireInfrastructure() throws IOException {
        // Skips the class (or fails in CI) before the Spring context starts if there is no infrastructure.
        TestInfrastructure.database();
        TestInfrastructure.spiceDb();
        if (temporalPort == 0) {
            try (ServerSocket socket = new ServerSocket(0)) {
                temporalPort = socket.getLocalPort();
            }
            // Lives as long as the JVM, like the cached Spring context that uses it.
            TestServer.createPortBoundServer(temporalPort, true);
        }
    }

    @DynamicPropertySource
    static void infrastructure(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> TestInfrastructure.database().jdbcUrl());
        registry.add("spring.datasource.username", () -> TestInfrastructure.database().username());
        registry.add("spring.datasource.password", () -> TestInfrastructure.database().password());
        registry.add("orgask.spicedb.endpoint", () -> TestInfrastructure.spiceDb().endpoint());
        registry.add("orgask.spicedb.preshared-key", () -> TestInfrastructure.spiceDb().presharedKey());
        registry.add("orgask.spicedb.plaintext", () -> "true");
        registry.add("orgask.authz.relay.interval", () -> "200ms");
        registry.add("orgask.temporal.target", () -> "localhost:" + temporalPort);
        registry.add("orgask.security.dev-identity.enabled", () -> "true");
    }

    private final HttpClient http = HttpClient.newHttpClient();
    private final JsonMapper json = JsonMapper.builder().build();

    @Autowired
    Environment environment;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    TenantTransactions transactions;

    @Autowired
    Authorizer authorizer;

    @Autowired
    SchemaManager schemaManager;

    @Autowired
    ApplicationContext context;

    @Test
    void slackIsOffUnlessEnabledAndNoticesGoToTheLog() {   // ADR-0020 AC1
        assertThat(context.getBeanNamesForType(SlackInteractions.class)).isEmpty();
        assertThat(context.getBean(HumanTaskNotifier.class)).isInstanceOf(LoggingHumanTaskNotifier.class);
        assertThat(context.getBean(CaseResultNotifier.class)).isInstanceOf(LoggingCaseResultNotifier.class);
    }

    @Test
    void healthEndpointIsUp() throws Exception {
        HttpResponse<String> response = send(HttpRequest.newBuilder(url("/actuator/health")));
        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.body()).contains("\"status\":\"UP\"");
    }

    @Test
    void migrationsAndSchemaAreApplied() {
        long migrations = jdbc.sql("select count(*) from flyway_schema_history where success").query(Long.class).single();
        assertThat(migrations).isGreaterThanOrEqualTo(8);
        assertThat(schemaManager.readSchema()).contains("definition node").contains("accept_from_ancestor");
    }

    @Test
    void scheduledRelaySyncsNewDataToSpiceDb() {
        Org org = Org.seed(jdbc, transactions);
        awaitTrue(() -> authorizer.check(ObjectRef.of("node", org.salesNode), "manage", SubjectRef.user(org.maya),
                Consistency.fullyConsistent()), "relay synced the hierarchy to SpiceDB");
    }

    @Test
    void askAnswerAndReadTheCaseOverHttp() throws Exception {
        Org org = Org.seed(jdbc, transactions);
        awaitTrue(() -> authorizer.check(ObjectRef.of("node", org.salesNode), "ask", SubjectRef.user(org.maya),
                Consistency.fullyConsistent()), "hierarchy synced");

        HttpResponse<String> asked = send(as(org, org.maya, HttpRequest.newBuilder(url("/api/v0/cases")))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString("""
                        {"originNodeId": "%s", "question": "How is the Q3 pipeline?", "humanSla": "PT2H"}
                        """.formatted(org.salesNode))));
        assertThat(asked.statusCode()).as(asked.body()).isEqualTo(202);
        String caseId = json.readTree(asked.body()).get("caseId").asString();
        assertThat(asked.headers().firstValue("Location")).hasValue("/api/v0/cases/" + caseId);

        JsonNode inbox = awaitJson(() -> getJson(org, org.sam, "/api/v0/inbox"), node -> !node.isEmpty(), "sam's inbox");
        assertThat(inbox.get(0).get("question").asString()).isEqualTo("How is the Q3 pipeline?");
        String requestId = inbox.get(0).get("requestId").asString();

        HttpResponse<String> answered = send(as(org, org.sam, HttpRequest.newBuilder(url("/api/v0/inbox/" + requestId + "/answer")))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString("{\"answer\": \"Strong: 12 deals in late stage.\"}")));
        assertThat(answered.statusCode()).as(answered.body()).isEqualTo(202);

        JsonNode closed = awaitJson(() -> getJson(org, org.maya, "/api/v0/cases/" + caseId),
                node -> node.get("status").asString().equals("answered"), "case answered");
        assertThat(closed.get("finalAnswer").asString()).isEqualTo("Strong: 12 deals in late stage.");
        assertThat(closed.get("gaps").isArray()).as("ADR-0024: gaps sit next to the answer").isTrue();
        assertThat(closed.get("gaps").size()).isZero();
        assertThat(closed.get("tasks").get(0).get("routingReason").asString()).contains("asks the node's holder");

        assertThat(send(as(org, org.zoe, HttpRequest.newBuilder(url("/api/v0/cases/" + caseId)))).statusCode())
                .isEqualTo(404);
    }

    @Test
    void reviewEndpointsAcceptOnlyAReviewSentToTheCaller() throws Exception {   // ADR-0022
        Org org = Org.seed(jdbc, transactions);
        awaitTrue(() -> authorizer.check(ObjectRef.of("node", org.salesNode), "ask", SubjectRef.user(org.maya),
                Consistency.fullyConsistent()), "hierarchy synced");
        HttpResponse<String> asked = send(as(org, org.maya, HttpRequest.newBuilder(url("/api/v0/cases")))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString("""
                        {"originNodeId": "%s", "question": "How is the Q3 pipeline?"}
                        """.formatted(org.salesNode))));
        assertThat(asked.statusCode()).as(asked.body()).isEqualTo(202);
        JsonNode inbox = awaitJson(() -> getJson(org, org.sam, "/api/v0/inbox"), node -> !node.isEmpty(), "sam's inbox");
        assertThat(inbox.get(0).get("kind").asString()).isEqualTo("answer");
        String question = inbox.get(0).get("requestId").asString();

        // A question is not a review: sam can't review or decide it.
        assertThat(send(as(org, org.sam, HttpRequest.newBuilder(url("/api/v0/inbox/" + question + "/review"))))
                .statusCode()).isEqualTo(409);
        assertThat(send(as(org, org.sam, HttpRequest.newBuilder(url("/api/v0/inbox/" + question + "/approve")))
                .POST(HttpRequest.BodyPublishers.noBody())).statusCode()).isEqualTo(409);
        HttpResponse<String> empty = send(as(org, org.sam,
                HttpRequest.newBuilder(url("/api/v0/inbox/" + question + "/rewrite")))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString("{\"answer\": \" \"}")));
        assertThat(empty.statusCode()).isEqualTo(400);
        assertThat(empty.body()).contains("the answer is empty");
        String claims = "{\"claims\": [{\"claimId\": \"" + java.util.UUID.randomUUID() + "\", \"action\": \"approve\"}]}";
        assertThat(send(as(org, org.sam, HttpRequest.newBuilder(url("/api/v0/inbox/" + question + "/claims")))
                .header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofString(claims)))
                .statusCode()).as("decided claim by claim only in a tool review").isEqualTo(409);
        assertThat(send(as(org, org.sam, HttpRequest.newBuilder(url("/api/v0/inbox/" + question + "/claims")))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString("{\"groups\": {\"g1\": \"approve\"}}"))).statusCode())
                .as("groups are accepted, and refused the same way").isEqualTo(409);

        // Someone it wasn't sent to doesn't learn that it exists.
        assertThat(send(as(org, org.zoe, HttpRequest.newBuilder(url("/api/v0/inbox/" + question + "/review"))))
                .statusCode()).isEqualTo(404);
        assertThat(send(as(org, org.zoe, HttpRequest.newBuilder(url("/api/v0/inbox/" + question + "/approve")))
                .POST(HttpRequest.BodyPublishers.noBody())).statusCode()).isEqualTo(404);
        assertThat(send(as(org, org.zoe, HttpRequest.newBuilder(url("/api/v0/inbox/" + question + "/claims")))
                .header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofString(claims)))
                .statusCode()).isEqualTo(404);
    }

    @Test
    void theDraftEndpointShowsADraftOnlyToItsRecipient() throws Exception {   // ADR-0023 AC10
        Org org = Org.seed(jdbc, transactions);
        awaitTrue(() -> authorizer.check(ObjectRef.of("node", org.salesNode), "ask", SubjectRef.user(org.maya),
                Consistency.fullyConsistent()), "hierarchy synced");
        assertThat(send(as(org, org.maya, HttpRequest.newBuilder(url("/api/v0/cases")))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString("""
                        {"originNodeId": "%s", "question": "How is the Q3 pipeline?"}
                        """.formatted(org.salesNode)))).statusCode()).isEqualTo(202);
        JsonNode inbox = awaitJson(() -> getJson(org, org.sam, "/api/v0/inbox"), node -> !node.isEmpty(), "sam's inbox");
        assertThat(inbox.get(0).get("hasNotes").asBoolean()).isFalse();
        assertThat(inbox.get(0).get("agentCouldNotDraft").isNull()).isTrue();
        String question = inbox.get(0).get("requestId").asString();

        // A plain question has no draft; someone it wasn't sent to doesn't learn it exists.
        assertThat(send(as(org, org.sam, HttpRequest.newBuilder(url("/api/v0/inbox/" + question + "/draft"))))
                .statusCode()).isEqualTo(404);
        assertThat(send(as(org, org.zoe, HttpRequest.newBuilder(url("/api/v0/inbox/" + question + "/draft"))))
                .statusCode()).isEqualTo(404);
    }

    @Test
    void aNodesHoldPolicyIsSetByItsHolderOverHttp() throws Exception {   // ADR-0022 AC12
        Org org = Org.seed(jdbc, transactions);
        awaitTrue(() -> authorizer.check(ObjectRef.of("node", org.salesNode), "configure", SubjectRef.user(org.sam),
                Consistency.fullyConsistent()), "hierarchy synced");
        String path = "/api/v0/nodes/" + org.salesNode + "/hold-policy";

        assertThat(getJson(org, org.sam, path).get("source").asString()).isEqualTo("built_in");
        HttpResponse<String> set = send(as(org, org.sam, HttpRequest.newBuilder(url(path)))
                .header("Content-Type", "application/json")
                .PUT(HttpRequest.BodyPublishers.ofString("""
                        {"holdWhen": ["conflict"], "onTimeout": "withhold_held", "reserve": "PT2H"}""")));
        assertThat(set.statusCode()).as(set.body()).isEqualTo(200);
        assertThat(json.readTree(set.body()).get("reserve").asString()).isEqualTo("PT2H");
        assertThat(getJson(org, org.maya, path).get("source").asString()).isEqualTo("node");   // the manager above

        HttpResponse<String> invalid = send(as(org, org.sam, HttpRequest.newBuilder(url(path)))
                .header("Content-Type", "application/json")
                .PUT(HttpRequest.BodyPublishers.ofString("{\"holdWhen\": [\"conflict\"], \"reserve\": \"PT30S\"}")));
        assertThat(invalid.statusCode()).isEqualTo(400);
        assertThat(invalid.body()).contains("reserve must be between 1 minute and 30 days");

        // zoe holds no node and isn't an admin: neither the node's policy nor the tenant default exists for her.
        assertThat(send(as(org, org.zoe, HttpRequest.newBuilder(url(path)))).statusCode()).isEqualTo(404);
        assertThat(send(as(org, org.zoe, HttpRequest.newBuilder(url(path))).DELETE()).statusCode()).isEqualTo(404);
        assertThat(send(as(org, org.zoe, HttpRequest.newBuilder(url("/api/v0/tenant/hold-policy")))).statusCode())
                .isEqualTo(404);

        HttpResponse<String> cleared = send(as(org, org.sam, HttpRequest.newBuilder(url(path))).DELETE());
        assertThat(cleared.statusCode()).isEqualTo(200);
        assertThat(json.readTree(cleared.body()).get("source").asString()).isEqualTo("built_in");
    }

    @Test
    void agentToolsAreSetUpOverHttpByAnAdminAndTheHolder() throws Exception {   // ADR-0025 §6
        Org org = Org.seed(jdbc, transactions);
        transactions.runInTenant(org.tenant, tx -> tx.sql("update users set is_admin = true where id = ?")
                .param(org.zoe).update());
        awaitTrue(() -> authorizer.check(ObjectRef.of("tenant", org.tenant.value()), "is_admin",
                SubjectRef.user(org.zoe), Consistency.fullyConsistent()), "zoe is an admin in SpiceDB");
        awaitTrue(() -> authorizer.check(ObjectRef.of("node", org.salesNode), "grant_tools", SubjectRef.user(org.sam),
                Consistency.fullyConsistent()), "sam holds the sales node in SpiceDB");

        HttpResponse<String> registered = send(as(org, org.zoe, HttpRequest.newBuilder(url("/api/v0/mcp-servers")))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString("""
                        {"name": "GitHub", "endpoint": "https://api.githubcopilot.com/mcp/",
                         "headers": {"X-MCP-Readonly": "true"}}""")));
        assertThat(registered.statusCode()).as(registered.body()).isEqualTo(201);
        String serverId = json.readTree(registered.body()).get("id").asString();
        String secret = "ORGASK_TOOL_SAM_GITHUB_" + org.tenant.value().toString().replace("-", "").toUpperCase(java.util.Locale.ROOT);
        HttpResponse<String> bound = send(as(org, org.zoe, HttpRequest.newBuilder(
                url("/api/v0/mcp-servers/" + serverId + "/credentials/" + org.sam)))
                .header("Content-Type", "application/json")
                .PUT(HttpRequest.BodyPublishers.ofString("{\"secretRef\": \"env:" + secret + "\"}")));
        assertThat(bound.statusCode()).as(bound.body()).isEqualTo(204);

        String tools = "/api/v0/nodes/" + org.salesNode + "/tools/" + serverId;
        String grant = """
                {"allowedTools": ["list_issues"], "allowedScopes": [{"owner": "acme", "repo": "payments-api"}],
                 "label": "confidential"}""";
        assertThat(send(as(org, org.maya, HttpRequest.newBuilder(url(tools))).header("Content-Type", "application/json")
                .PUT(HttpRequest.BodyPublishers.ofString(grant))).statusCode())
                .as("the manager above can't switch tools on with sam's token").isEqualTo(404);
        HttpResponse<String> granted = send(as(org, org.sam, HttpRequest.newBuilder(url(tools)))
                .header("Content-Type", "application/json").PUT(HttpRequest.BodyPublishers.ofString(grant)));
        assertThat(granted.statusCode()).as(granted.body()).isEqualTo(200);
        assertThat(json.readTree(granted.body()).get("holderHasCredential").asBoolean()).isTrue();

        String list = "/api/v0/nodes/" + org.salesNode + "/tools";
        HttpResponse<String> seen = send(as(org, org.maya, HttpRequest.newBuilder(url(list))));
        assertThat(seen.statusCode()).isEqualTo(200);
        assertThat(seen.body()).contains("list_issues").doesNotContain("env:");
        assertThat(send(as(org, org.zoe, HttpRequest.newBuilder(url(list)))).statusCode())
                .as("an admin gets no say over a node's tools").isEqualTo(404);
        assertThat(send(as(org, org.maya, HttpRequest.newBuilder(url(tools))).DELETE()).statusCode()).isEqualTo(204);
        assertThat(send(as(org, org.sam, HttpRequest.newBuilder(url(list)))).body()).isEqualTo("[]");
    }

    @Test
    void anAdminSetsHowLongCasesRunAndAnAskWithoutATimeoutUsesIt() throws Exception {   // ADR-0022 AC14
        Org org = Org.seed(jdbc, transactions);
        transactions.runInTenant(org.tenant, tx -> tx.sql("update users set is_admin = true where id = ?")
                .param(org.zoe).update());
        awaitTrue(() -> authorizer.check(ObjectRef.of("tenant", org.tenant.value()), "is_admin",
                SubjectRef.user(org.zoe), Consistency.fullyConsistent()), "zoe is an admin in SpiceDB");
        awaitTrue(() -> authorizer.check(ObjectRef.of("node", org.salesNode), "ask", SubjectRef.user(org.maya),
                Consistency.fullyConsistent()), "hierarchy synced");

        HttpResponse<String> set = send(as(org, org.zoe, HttpRequest.newBuilder(url("/api/v0/tenant/case-timeout")))
                .header("Content-Type", "application/json")
                .PUT(HttpRequest.BodyPublishers.ofString("{\"timeout\": \"P7D\"}")));
        assertThat(set.statusCode()).as(set.body()).isEqualTo(200);
        assertThat(json.readTree(set.body()).get("source").asString()).isEqualTo("tenant");
        assertThat(send(as(org, org.sam, HttpRequest.newBuilder(url("/api/v0/tenant/case-timeout")))
                .header("Content-Type", "application/json")
                .PUT(HttpRequest.BodyPublishers.ofString("{\"timeout\": \"PT1H\"}"))).statusCode()).isEqualTo(404);

        assertThat(timeoutMillis(org, ask(org, ""))).isEqualTo(Duration.ofDays(7).toMillis());
        // A timeout of its own still wins, and the default SLA shrinks to fit it.
        String shortCase = ask(org, ", \"timeout\": \"PT2H\"");
        assertThat(timeoutMillis(org, shortCase)).isEqualTo(Duration.ofHours(2).toMillis());
    }

    /** Asks maya's question at sam's node, with {@code extraFields} (e.g. {@code , "timeout": "PT2H"}); returns the case id. */
    private String ask(Org org, String extraFields) throws Exception {
        String body = """
                {"originNodeId": "%s", "question": "How is the Q3 pipeline?"%s}""".formatted(org.salesNode, extraFields);
        HttpResponse<String> asked = send(as(org, org.maya, HttpRequest.newBuilder(url("/api/v0/cases")))
                .header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofString(body)));
        assertThat(asked.statusCode()).as(asked.body()).isEqualTo(202);
        return json.readTree(asked.body()).get("caseId").asString();
    }

    private long timeoutMillis(Org org, String caseId) {
        return transactions.inTenant(org.tenant, tx -> tx.sql("select (limits ->> 'timeout_ms')::bigint from cases where id = ?")
                .param(UUID.fromString(caseId)).query(Long.class).single());
    }

    @Test
    void requestsWithoutIdentityAreRejected() throws Exception {
        assertThat(send(HttpRequest.newBuilder(url("/api/v0/inbox"))).statusCode()).isEqualTo(401);
    }

    @Test
    void invalidQuestionsAreBadRequests() throws Exception {
        Org org = Org.seed(jdbc, transactions);
        HttpResponse<String> response = send(as(org, org.maya, HttpRequest.newBuilder(url("/api/v0/cases")))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString("{\"originNodeId\": \"%s\", \"question\": \"Q?\", \"maxDepth\": 99}"
                        .formatted(org.salesNode))));
        assertThat(response.statusCode()).isEqualTo(400);
        assertThat(response.body()).contains("maxDepth must be between 1 and 8");
    }

    // ------------------------------------------------------------------ helpers

    private URI url(String path) {
        return URI.create("http://localhost:" + environment.getRequiredProperty("local.server.port") + path);
    }

    private static HttpRequest.Builder as(Org org, UUID user, HttpRequest.Builder request) {
        return request.header("X-OrgAsk-Tenant", org.tenant.toString()).header("X-OrgAsk-User", user.toString());
    }

    private HttpResponse<String> send(HttpRequest.Builder request) throws IOException, InterruptedException {
        return http.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    private JsonNode getJson(Org org, UUID user, String path) {
        try {
            HttpResponse<String> response = send(as(org, user, HttpRequest.newBuilder(url(path))));
            assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
            return json.readTree(response.body());
        } catch (IOException e) {
            throw new AssertionError(e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new AssertionError(e);
        }
    }

    private static JsonNode awaitJson(Supplier<JsonNode> fetch, java.util.function.Predicate<JsonNode> done, String what) {
        Instant deadline = Instant.now().plusSeconds(20);
        while (true) {
            JsonNode node = fetch.get();
            if (done.test(node)) {
                return node;
            }
            if (Instant.now().isAfter(deadline)) {
                throw new AssertionError("timed out waiting for " + what + "; last: " + node);
            }
            pause();
        }
    }

    private static void awaitTrue(Supplier<Boolean> condition, String what) {
        Instant deadline = Instant.now().plus(Duration.ofSeconds(20));
        while (!condition.get()) {
            if (Instant.now().isAfter(deadline)) {
                throw new AssertionError("timed out waiting for " + what);
            }
            pause();
        }
    }

    private static void pause() {
        try {
            Thread.sleep(100);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new AssertionError(e);
        }
    }

    /** A tenant with maya at the top and sam heading sales under her; zoe holds no node. */
    private record Org(TenantId tenant, UUID maya, UUID sam, UUID zoe, UUID ceoNode, UUID salesNode) {

        static Org seed(JdbcClient jdbc, TenantTransactions transactions) {
            Org org = new Org(TenantId.generate(), Uuid7.generate(), Uuid7.generate(), Uuid7.generate(),
                    Uuid7.generate(), Uuid7.generate());
            UUID graph = Uuid7.generate();
            jdbc.sql("insert into tenants (id, slug, name) values (?, ?, 'App test')")
                    .params(org.tenant.value(), "app-" + org.tenant.value().toString().substring(24)).update();
            transactions.runInTenant(org.tenant, tx -> {
                for (UUID user : new UUID[] {org.maya, org.sam, org.zoe}) {
                    tx.sql("insert into users (id, tenant_id, email, display_name) values (?, ?, ?, 'Someone')")
                            .params(user, org.tenant.value(), user + "@app.test").update();
                }
                tx.sql("insert into graphs (id, tenant_id, kind, name) values (?, ?, 'canonical', 'Org')")
                        .params(graph, org.tenant.value()).update();
                tx.sql("insert into nodes (id, tenant_id, graph_id, title) values (?, ?, ?, 'CEO')")
                        .params(org.ceoNode, org.tenant.value(), graph).update();
                tx.sql("insert into nodes (id, tenant_id, graph_id, parent_id, title) values (?, ?, ?, ?, 'VP Sales')")
                        .params(org.salesNode, org.tenant.value(), graph, org.ceoNode).update();
                for (UUID[] holder : new UUID[][] {{org.ceoNode, org.maya}, {org.salesNode, org.sam}}) {
                    tx.sql("insert into node_assignments (id, tenant_id, node_id, user_id, kind) values (?, ?, ?, ?, 'holder')")
                            .params(Uuid7.generate(), org.tenant.value(), holder[0], holder[1]).update();
                }
            });
            return org;
        }
    }
}
