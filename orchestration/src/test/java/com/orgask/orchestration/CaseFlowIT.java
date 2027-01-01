package com.orgask.orchestration;

import static java.util.stream.Collectors.toMap;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.assertj.core.api.Assertions.entry;
import static org.assertj.core.api.Assertions.tuple;

import com.orgask.authz.AuthzSchema;
import com.orgask.authz.spicedb.SpiceDbClient;
import com.orgask.authz.sync.AuthzOutboxRelay;
import com.orgask.core.TenantId;
import com.orgask.core.UserId;
import com.orgask.core.Uuid7;
import com.orgask.orchestration.agents.LlmAgentAnswerer;
import com.orgask.orchestration.agents.ToolCallResult;
import com.orgask.orchestration.aggregation.Aggregator;
import com.orgask.orchestration.notify.CaseResultNotice;
import com.orgask.orchestration.notify.HumanTaskNotice;
import com.orgask.orchestration.notify.HumanTaskNotifier;
import com.orgask.orchestration.notify.RequestClosed;
import com.orgask.llm.EnvSecretResolver;
import com.orgask.llm.LlmException;
import com.orgask.llm.LlmRequest;
import com.orgask.llm.LlmToolCall;
import com.orgask.llm.ReasoningEffort;
import com.orgask.orchestration.models.Aggregators;
import com.orgask.orchestration.models.ModelClients;
import com.orgask.orchestration.models.Routers;
import com.orgask.orchestration.routing.RuleBasedRouter;
import com.orgask.orchestration.workflow.CaseActivitiesImpl;
import com.orgask.orchestration.workflow.CaseLimits;
import com.orgask.orchestration.workflow.OrchestrationWorker;
import com.orgask.orchestration.workflow.ReviewDecision;
import com.orgask.orchestration.workflow.TaskOutcome;
import com.orgask.orchestration.workflow.TaskWorkflow;
import com.orgask.orchestration.workflow.WorkflowIds;
import com.orgask.persistence.TenantTransactions;
import com.orgask.testsupport.TestInfrastructure;
import io.temporal.testing.TestWorkflowEnvironment;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Queue;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.regex.Pattern;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * Whole case flows: real Postgres and SpiceDB, the real workflows on Temporal's in-memory test server
 * (which skips time while waiting, so SLAs and deadlines take milliseconds).
 *
 * <pre>
 * ceo (maya)
 * ├── vp_eng (priya)
 * │   ├── backend_bot (agent)
 * │   └── frontend_lead (carol)
 * └── vp_sales (sam)
 * zoe holds no node
 * </pre>
 */
@Timeout(60)
class CaseFlowIT {

    private static final Duration HOUR = Duration.ofHours(1);
    private static final long MINUTE_MS = 60_000;

    private static SpiceDbClient spiceDb;
    private static DataSource dataSource;

    private TestWorkflowEnvironment temporal;
    private Org org;
    private AuthzOutboxRelay relay;
    private CaseService cases;
    private HumanTaskService humans;
    private HoldPolicyService policies;
    private TenantSettingsService settings;
    private final Queue<HumanTaskNotice> notices = new ConcurrentLinkedQueue<>();
    private final Queue<RequestClosed> closedRequests = new ConcurrentLinkedQueue<>();
    /** When set, every notification fails (ADR-0020 AC15). */
    private volatile boolean failNotices;
    /** Results told to askers (FR-B13), and whether telling them fails. */
    private final Queue<CaseResultNotice> results = new ConcurrentLinkedQueue<>();
    private volatile boolean failResults;
    /** What the routing model answers, once a test sets a router model on the tenant's provider. */
    private volatile Function<LlmRequest, Map<String, Object>> routing = request -> Map.of("action", "decline",
            "targets", List.of(), "reason", "unscripted");
    /** What backend_bot's model answers (and a hybrid node's agent, in the hybrid tests). */
    private volatile Function<LlmRequest, Map<String, Object>> agent = request -> defaultAgentAnswer();

    private static Map<String, Object> defaultAgentAnswer() {
        return Map.of("answered", true, "answer", "3 services, 2 engineers on call.", "confidence", 0.8,
                "declineReason", "", "claims", List.of(Map.of("text", "2 engineers on call", "label", "confidential",
                        "categories", List.of("hr"))));
    }
    /** What the aggregating model answers; by default nothing usable, so aggregation falls back to rules. */
    private volatile Function<LlmRequest, Map<String, Object>> aggregation = request -> Map.of("claims", List.of(),
            "conflicts", List.of());
    /** The tenant's model: one fake for every use, told apart by the output schema the request asks for. */
    private final FakeLlmClient model = new FakeLlmClient(request -> switch (request.output().name()) {
        case "agent_answer", "agent_answer_with_tools" -> agent.apply(request);
        case "aggregated_answer" -> aggregation.apply(request);
        default -> routing.apply(request);
    });

    /** The tool servers backend_bot may reach (ADR-0025); GitHub answers every call with {@link #ISSUES}. */
    private final FakeToolGateway tools = new FakeToolGateway().server("GitHub",
            List.of(FakeToolGateway.tool("list_issues", "owner", "repo", "state"), FakeToolGateway.tool("search_code", "query")),
            (name, arguments) -> FakeToolGateway.ok(ISSUES));
    private static final String ISSUES = "[{\"number\": 42, \"title\": \"Card numbers logged in debug mode\"}]";
    /**
     * The secrets references point at. A reference belongs to one user across tenants (V13), and test tenants share
     * a database, so each test's GitHub token gets its own name ({@link #tokenOf("zoe")}).
     */
    private final Map<String, String> secrets = new ConcurrentHashMap<>(Map.of("TEST_LLM_KEY", "sk-test"));

    @BeforeAll
    static void connect() {
        dataSource = TestInfrastructure.database().dataSource();
        TestInfrastructure.SpiceDb endpoint = TestInfrastructure.spiceDb();
        spiceDb = SpiceDbClient.connect(endpoint.endpoint(), endpoint.presharedKey(), true, Duration.ofSeconds(10));
        spiceDb.ensureSchema(AuthzSchema.text());
    }

    @AfterAll
    static void disconnect() {
        if (spiceDb != null) {
            spiceDb.close();
        }
    }

    @BeforeEach
    void start() {
        TenantTransactions transactions = new TenantTransactions(dataSource);
        org = Org.seed(dataSource, transactions);
        relay = new AuthzOutboxRelay(transactions, spiceDb);
        syncAuthz();

        temporal = TestWorkflowEnvironment.newInstance();
        EnvSecretResolver resolver = new EnvSecretResolver(secrets::get);
        ModelClients modelClients = new ModelClients(resolver, endpoint -> model);
        OrchestrationWorker.register(temporal.getWorkerFactory(), new CaseActivitiesImpl(transactions, spiceDb,
                new Routers(modelClients, new RuleBasedRouter()), new Aggregators(modelClients, new Aggregator()),
                new LlmAgentAnswerer(modelClients::client, tools), resolver,
                new HumanTaskNotifier() {
                    @Override
                    public void notify(HumanTaskNotice notice) {
                        if (failNotices) {
                            throw new IllegalStateException("chat is down");   // not retried: fails the activity at once
                        }
                        notices.add(notice);
                    }

                    @Override
                    public void closed(RequestClosed request) {
                        closedRequests.add(request);
                    }
                },
                notice -> {
                    if (failResults) {
                        throw new IllegalStateException("chat is down");
                    }
                    results.add(notice);
                }));
        temporal.start();
        Clock serverClock = new Clock() {
            @Override
            public ZoneId getZone() {
                return ZoneOffset.UTC;
            }

            @Override
            public Clock withZone(ZoneId zone) {
                throw new UnsupportedOperationException();
            }

            @Override
            public Instant instant() {
                return Instant.ofEpochMilli(temporal.currentTimeMillis());
            }
        };
        cases = new CaseService(transactions, spiceDb, temporal.getWorkflowClient(), serverClock);
        humans = new HumanTaskService(transactions, spiceDb, temporal.getWorkflowClient());
        policies = new HoldPolicyService(transactions, spiceDb);
        settings = new TenantSettingsService(transactions, spiceDb);
    }

    @AfterEach
    void stop() {
        if (temporal != null) {
            temporal.close();
        }
    }

    @Test
    void questionRoutesDownAndAnswersRollUp() {
        UUID caseId = cases.ask(org.tenant(), org.user("maya"), org.id("ceo"),
                "Who is on call and is the launch on track?", CaseLimits.defaults());

        answer("carol", "Frontend is on track for Friday.");
        answer("sam", "Two launch customers are waiting.");
        TaskOutcome outcome = result(caseId);

        assertThat(outcome.kind()).isEqualTo("answer");
        CaseView view = cases.view(org.tenant(), org.user("maya"), caseId);
        assertThat(view.status()).isEqualTo("answered");
        assertThat(view.finalAnswer())
                .contains("vp_eng").contains("3 services, 2 engineers on call.")
                .contains("Frontend is on track for Friday.").contains("Two launch customers are waiting.")
                .doesNotContain("Not covered");
        assertThat(view.tasks()).extracting(CaseView.TaskView::nodeTitle, CaseView.TaskView::state,
                        CaseView.TaskView::producedBy)
                .containsExactlyInAnyOrder(
                        tuple("ceo", "submitted", "system"),
                        tuple("vp_eng", "submitted", "system"),
                        tuple("vp_sales", "submitted", "human"),
                        tuple("backend_bot", "submitted", "agent"),
                        tuple("frontend_lead", "submitted", "human"));
        assertThat(view.tasks()).filteredOn(t -> t.nodeTitle().equals("ceo")).singleElement()
                .satisfies(t -> assertThat(t.routingReason()).contains("asks all 2 direct reports"));

        // Provenance (FR-B5): the agent's confidential HR claim reaches the root unchanged and traces back.
        List<Map<String, Object>> chain = org.query("""
                with recursive chain as (
                    select cl.id, cl.label, cl.categories, cl.derived_from_claim_ids, 0 as hops
                    from cases c join claims cl on cl.response_id = c.final_response_id
                    where c.id = ? and cl.text = '2 engineers on call'
                    union all
                    select src.id, src.label, src.categories, src.derived_from_claim_ids, chain.hops + 1
                    from chain join claims src on src.id = any (chain.derived_from_claim_ids)
                )
                select label, categories::text as categories, hops from chain order by hops
                """, caseId);
        assertThat(chain).extracting(row -> row.get("hops")).containsExactly(0, 1, 2);
        assertThat(chain).extracting(row -> row.get("label")).containsOnly("confidential");
        assertThat(chain).extracting(row -> row.get("categories")).containsOnly("{hr}");

        // The agent's answer (ADR-0019 AC10): produced by the agent with the provider's default model, its
        // confidence and token usage, and an agent source on its claim.
        assertThat(org.query("""
                select r.produced_by, r.model, r.confidence::text as confidence,
                       (r.cost ->> 'input_tokens')::int as input_tokens, cl.sources::text as sources
                from responses r join tasks t on t.id = r.task_id join claims cl on cl.response_id = r.id
                where t.case_id = ? and t.assignee_node_id = ?""", caseId, org.id("backend_bot")))
                .singleElement().satisfies(row -> {
                    assertThat(row.get("produced_by")).isEqualTo("agent");
                    assertThat(row.get("model")).isEqualTo("muse-spark-1.3");
                    assertThat(row.get("confidence")).isEqualTo("0.80");
                    assertThat(row.get("input_tokens")).isEqualTo(100);
                    assertThat((String) row.get("sources")).contains("\"type\": \"agent\"")
                            .contains(org.id("backend_bot").toString());
                });
    }

    @Test
    void onlyPeopleWhoMayAskCanOpenACase() {
        assertThatThrownBy(() -> cases.ask(org.tenant(), org.user("zoe"), org.id("ceo"), "Q?", CaseLimits.defaults()))
                .isInstanceOf(NotFoundException.class);
        assertThatThrownBy(() -> cases.ask(org.tenant(), org.user("sam"), org.id("vp_eng"), "Q?", CaseLimits.defaults()))
                .isInstanceOf(NotFoundException.class);
        assertThatThrownBy(() -> cases.ask(org.tenant(), org.user("maya"), org.id("ceo"), " ", CaseLimits.defaults()))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void othersCannotSeeTheCase() {
        UUID caseId = cases.ask(org.tenant(), org.user("maya"), org.id("vp_sales"), "Pipeline?", CaseLimits.defaults());
        assertThat(cases.view(org.tenant(), org.user("maya"), caseId).question()).isEqualTo("Pipeline?");
        assertThatThrownBy(() -> cases.view(org.tenant(), org.user("priya"), caseId)).isInstanceOf(NotFoundException.class);
        assertThatThrownBy(() -> cases.view(TenantId.generate(), org.user("maya"), caseId))
                .isInstanceOf(NotFoundException.class);
    }

    @Test
    void missedSlaRemindsThenEscalatesToTheParentHolder() {
        // sam (sales) may consult frontend_lead; priya, the holder above carol, isn't the asker (#22).
        consultableBySales("frontend_lead");
        UUID caseId = cases.ask(org.tenant(), org.user("sam"), org.id("frontend_lead"), "Release blockers?",
                new CaseLimits(4, 8, Duration.ofDays(1).toMillis(), HOUR.toMillis()));
        UUID carolRequest = awaitInbox("carol").requestId();

        temporal.sleep(HOUR.plusMinutes(1));
        await(() -> notices.stream().anyMatch(n -> n.requestId().equals(carolRequest) && n.reminder()), "reminder sent");
        assertThat(humans.inbox(org.tenant(), org.user("priya"))).isEmpty();

        temporal.sleep(HOUR.plusMinutes(1));
        HumanTaskView escalated = awaitInbox("priya");
        assertThat(escalated.nodeTitle()).isEqualTo("frontend_lead");
        assertThat(humans.inbox(org.tenant(), org.user("carol"))).singleElement()
                .satisfies(item -> assertThat(item.status()).isEqualTo("escalated"));
        assertThat(closedRequests).as("escalated isn't closed: carol can still answer (#17)").isEmpty();

        humans.answer(org.tenant(), org.user("priya"), escalated.requestId(), "No blockers on frontend.", false);
        TaskOutcome outcome = result(caseId);
        assertThat(closedRequests).as("priya answered: carol's DM says so (#17)")
                .containsExactly(new RequestClosed(org.tenant().value(), carolRequest, RequestClosed.Reason.CANCELLED));

        assertThat(outcome.kind()).isEqualTo("answer");
        assertThat(cases.view(org.tenant(), org.user("sam"), caseId).finalAnswer()).contains("No blockers on frontend.");
        assertThat(org.query("select approved_by_user_id from responses r join tasks t on t.id = r.task_id "
                + "join nodes n on n.id = t.assignee_node_id where t.case_id = ? and n.title = 'frontend_lead'", caseId))
                .singleElement().satisfies(row -> assertThat(row.get("approved_by_user_id")).isEqualTo(org.id("priya")));
    }

    @Test
    void aDeactivatedHolderIsNotAskedTheirNodeIsVacant() {   // #21
        org.run(jdbc -> jdbc.sql("update users set status = 'deactivated', deactivated_at = now() where id = ?")
                .param(org.id("carol")).update());
        UUID caseId = cases.ask(org.tenant(), org.user("priya"), org.id("vp_eng"), "Release blockers?",
                new CaseLimits(4, 8, Duration.ofDays(1).toMillis(), HOUR.toMillis()));

        result(caseId);
        assertThat(org.query("select 1 from hitl_requests where recipient_user_id = ?", org.id("carol")))
                .as("nobody waits on a person who has left").isEmpty();
        assertThat(cases.view(org.tenant(), org.user("priya"), caseId).gaps())
                .anySatisfy(gap -> assertThat(gap.node()).isEqualTo("frontend_lead"));
    }

    @Test
    void escalationSkipsTheAskerAndGoesToTheNextHolderUp() {   // #22
        // priya asks at her own node; carol is late. The holder above carol is priya, the asker: go on up to maya.
        UUID caseId = cases.ask(org.tenant(), org.user("priya"), org.id("vp_eng"), "Release blockers?",
                new CaseLimits(4, 8, Duration.ofDays(1).toMillis(), HOUR.toMillis()));
        awaitInbox("carol");

        temporal.sleep(HOUR.plusMinutes(1));
        temporal.sleep(HOUR.plusMinutes(1));
        HumanTaskView escalated = awaitInbox("maya");

        assertThat(escalated.nodeTitle()).isEqualTo("frontend_lead");
        assertThat(humans.inbox(org.tenant(), org.user("priya"))).as("the asker never answers her own question").isEmpty();
        humans.answer(org.tenant(), org.user("maya"), escalated.requestId(), "No blockers on frontend.", false);
        result(caseId);
        assertThat(cases.view(org.tenant(), org.user("priya"), caseId).finalAnswer()).contains("No blockers on frontend.");
    }

    @Test
    void escalationSkipsANodeNobodyHolds() {   // #22
        // vp_eng loses its holder; sam asks and carol is late: nobody holds the node above her, so maya (above it) is asked.
        org.run(jdbc -> jdbc.sql("update node_assignments set ends_at = now() where node_id = ?")
                .param(org.id("vp_eng")).update());
        consultableBySales("frontend_lead");
        cases.ask(org.tenant(), org.user("sam"), org.id("frontend_lead"), "Release blockers?",
                new CaseLimits(4, 8, Duration.ofDays(1).toMillis(), HOUR.toMillis()));
        awaitInbox("carol");

        temporal.sleep(HOUR.plusMinutes(1));
        temporal.sleep(HOUR.plusMinutes(1));

        assertThat(awaitInbox("maya").nodeTitle()).isEqualTo("frontend_lead");
    }

    @Test
    void escalationSkipsTheLatePersonsOwnActingRoleAbove() {   // #22, review finding
        // carol is also acting vp_eng: escalating to "the holder above" would reach carol again; it goes on to maya.
        org.run(jdbc -> {
            jdbc.sql("update node_assignments set ends_at = now() where node_id = ?").param(org.id("vp_eng")).update();
            jdbc.sql("""
                            insert into node_assignments (id, tenant_id, node_id, user_id, kind, starts_at)
                            values (?, ?, ?, ?, 'holder', now())""")
                    .params(Uuid7.generate(), org.tenant().value(), org.id("vp_eng"), org.id("carol")).update();
        });
        consultableBySales("frontend_lead");
        cases.ask(org.tenant(), org.user("sam"), org.id("frontend_lead"), "Release blockers?",
                new CaseLimits(4, 8, Duration.ofDays(1).toMillis(), HOUR.toMillis()));
        awaitInbox("carol");

        temporal.sleep(HOUR.plusMinutes(1));
        temporal.sleep(HOUR.plusMinutes(1));

        assertThat(awaitInbox("maya").nodeTitle()).isEqualTo("frontend_lead");
    }

    @Test
    void withNobodyAboveButTheAskerTheQuestionStaysWithTheLatePerson() {   // #22
        // maya asks at frontend_lead; vp_eng is vacant and maya, above it, is the asker: nobody else to ask.
        org.run(jdbc -> jdbc.sql("update node_assignments set ends_at = now() where node_id = ?")
                .param(org.id("vp_eng")).update());
        UUID caseId = cases.ask(org.tenant(), org.user("maya"), org.id("frontend_lead"), "Release blockers?",
                new CaseLimits(4, 8, Duration.ofDays(1).toMillis(), HOUR.toMillis()));
        UUID carolRequest = awaitInbox("carol").requestId();

        temporal.sleep(HOUR.plusMinutes(1));
        temporal.sleep(HOUR.plusMinutes(1));

        assertThat(org.query("select recipient_user_id from hitl_requests h join tasks t on t.id = h.task_id "
                + "where t.case_id = ?", caseId)).extracting(row -> row.get("recipient_user_id"))
                .as("no request for the asker").containsExactly(org.id("carol"));
        humans.answer(org.tenant(), org.user("carol"), carolRequest, "No blockers.", false);
        assertThat(result(caseId).kind()).isEqualTo("answer");
    }

    @Test
    void aQuestionNobodyAnswersBeforeTheDeadlineIsUnanswered() {   // #16
        UUID caseId = cases.ask(org.tenant(), org.user("maya"), org.id("frontend_lead"), "Release blockers?",
                new CaseLimits(4, 8, Duration.ofHours(3).toMillis(), HOUR.toMillis()));
        awaitInbox("carol");

        assertThat(result(caseId).kind()).isEqualTo("timed_out");
        assertThat(cases.view(org.tenant(), org.user("maya"), caseId).status()).isEqualTo("unanswered");
    }

    @Test
    void deadlineClosesTheCaseWithAPartialAnswer() {
        UUID caseId = cases.ask(org.tenant(), org.user("maya"), org.id("ceo"), "Status?",
                new CaseLimits(4, 8, Duration.ofHours(3).toMillis(), Duration.ofHours(2).toMillis()));
        answer("carol", "On track.");
        awaitInbox("sam");

        TaskOutcome outcome = result(caseId);

        assertThat(outcome.kind()).isEqualTo("partial");
        CaseView view = cases.view(org.tenant(), org.user("maya"), caseId);
        assertThat(view.status()).isEqualTo("partially_answered");
        // ADR-0024 §4: the gaps are data next to the answer, not a paragraph in it
        assertThat(view.finalAnswer()).contains("On track.").doesNotContain("Not covered").doesNotContain("vp_sales");
        assertThat(view.gaps()).containsExactly(new GapView("vp_sales", "timed_out", ""));
        // ADR-0024: the gaps are data, stored with each partial answer on the way up (V12)
        assertThat(org.query("""
                select n.title, r.kind, r.gaps::text as gaps from responses r join tasks t on t.id = r.task_id
                join nodes n on n.id = t.assignee_node_id where t.case_id = ? and r.status = 'submitted'
                order by t.depth""", caseId))
                .extracting(row -> row.get("title"), row -> row.get("kind"), row -> row.get("gaps"))
                .startsWith(tuple("ceo", "partial",
                        "[{\"node\": \"vp_sales\", \"text\": \"\", \"reason\": \"timed_out\"}]"));
        assertThat(humans.inbox(org.tenant(), org.user("sam"))).isEmpty();
    }

    @Test
    void depthLimitStopsDelegationAndAsksTheManager() {
        UUID caseId = cases.ask(org.tenant(), org.user("maya"), org.id("ceo"), "Headcount?",
                new CaseLimits(1, 8, Duration.ofDays(1).toMillis(), HOUR.toMillis()));
        answer("priya", "Engineering: 14.");
        answer("sam", "Sales: 6.");

        assertThat(result(caseId).kind()).isEqualTo("answer");
        assertThat(cases.view(org.tenant(), org.user("maya"), caseId).tasks())
                .extracting(CaseView.TaskView::nodeTitle).containsExactlyInAnyOrder("ceo", "vp_eng", "vp_sales");
    }

    @Test
    void delegationOnlyReachesNodesAuthorizationConfirms() {
        // A report added after the last sync is unknown to SpiceDB, so the hop check refuses it.
        org.run(jdbc -> org.node(jdbc, "vp_new", "ceo", "zoe"));
        UUID caseId = cases.ask(org.tenant(), org.user("maya"), org.id("ceo"), "Headcount?",
                new CaseLimits(1, 8, Duration.ofDays(1).toMillis(), HOUR.toMillis()));
        answer("priya", "Engineering: 14.");
        answer("sam", "Sales: 6.");

        assertThat(result(caseId).kind()).isEqualTo("answer");
        CaseView view = cases.view(org.tenant(), org.user("maya"), caseId);
        assertThat(view.tasks()).extracting(CaseView.TaskView::nodeTitle).doesNotContain("vp_new");
        assertThat(view.tasks()).filteredOn(t -> t.nodeTitle().equals("ceo")).singleElement()
                .satisfies(t -> assertThat(t.routingReason()).as("the asker can't tell that there is a third")
                        .isEqualTo("rule-based routing: asks all 2 direct reports"));
        assertThat(refusals(caseId)).as("whoever runs OrgAsk can").containsExactly(org.id("vp_new").toString());
        assertThat(humans.inbox(org.tenant(), org.user("zoe"))).isEmpty();
    }

    @Test
    void theAskerIsNeverAskedTheirOwnQuestion() {
        UUID caseId = cases.ask(org.tenant(), org.user("sam"), org.id("vp_sales"), "Pipeline?", CaseLimits.defaults());

        assertThat(result(caseId).kind()).isEqualTo("declined");
        CaseView view = cases.view(org.tenant(), org.user("sam"), caseId);
        assertThat(view.status()).as("the org couldn't answer; nothing failed (#16)").isEqualTo("unanswered");
        assertThat(view.tasks()).singleElement().satisfies(task -> {
            assertThat(task.state()).isEqualTo("declined");
            assertThat(task.routingReason()).contains("holder is the asker");
        });
    }

    @Test
    void onlyTheRecipientCanAnswerAndOnlyOnce() {
        UUID caseId = cases.ask(org.tenant(), org.user("maya"), org.id("vp_sales"), "Pipeline?", CaseLimits.defaults());
        HumanTaskView request = awaitInbox("sam");

        assertThatThrownBy(() -> humans.answer(org.tenant(), org.user("carol"), request.requestId(), "x", false))
                .isInstanceOf(NotFoundException.class);
        assertThatThrownBy(() -> humans.answer(org.tenant(), org.user("sam"), request.requestId(), "", false))
                .isInstanceOf(IllegalArgumentException.class);

        humans.answer(org.tenant(), org.user("sam"), request.requestId(), "Strong.", false);
        assertThat(result(caseId).kind()).isEqualTo("answer");
        assertThatThrownBy(() -> humans.answer(org.tenant(), org.user("sam"), request.requestId(), "Again", false))
                .isInstanceOf(ConflictException.class);
    }

    // ------------------------------------------------------------------ LLM routing (ADR-0019)

    @Test
    void withoutARouterModelRoutingStaysRuleBased() {
        UUID caseId = cases.ask(org.tenant(), org.user("priya"), org.id("vp_eng"), "Release blockers?",
                CaseLimits.defaults());
        answer("carol", "None on frontend.");

        assertThat(result(caseId).kind()).isEqualTo("answer");
        assertThat(routingRequests()).isEmpty();
        assertThat(cases.view(org.tenant(), org.user("priya"), caseId).tasks())
                .filteredOn(t -> t.nodeTitle().equals("vp_eng")).singleElement()
                .satisfies(t -> {
                    assertThat(t.router()).isEqualTo("rule-based-v0");
                    assertThat(t.routingModel()).isNull();
                });
    }

    @Test
    void aRouterModelAsksOnlyTheChosenReportsWithTailoredQuestions() {
        useRouterModel("muse-ember-1.1");
        routing = request -> {
            if (offers(request, "vp_eng")) {
                return delegate(Map.of("vp_eng", "Is engineering ready for Friday's launch?"), "Launch readiness is engineering.");
            }
            return delegate(Map.of("frontend_lead", "Is the web app ready for Friday's launch?"), "Only the web app ships.");
        };

        UUID caseId = cases.ask(org.tenant(), org.user("maya"), org.id("ceo"), "Is the launch on track?",
                CaseLimits.defaults());
        answer("carol", "Yes, the web app is ready.");

        assertThat(result(caseId).kind()).isEqualTo("answer");
        CaseView view = cases.view(org.tenant(), org.user("maya"), caseId);
        assertThat(view.tasks()).extracting(CaseView.TaskView::nodeTitle, CaseView.TaskView::question)
                .containsExactlyInAnyOrder(
                        tuple("ceo", "Is the launch on track?"),
                        tuple("vp_eng", "Is engineering ready for Friday's launch?"),
                        tuple("frontend_lead", "Is the web app ready for Friday's launch?"));
        assertThat(view.tasks()).filteredOn(t -> t.depth() < 2).allSatisfy(t -> {
            assertThat(t.router()).isEqualTo("llm");
            assertThat(t.routingModel()).isEqualTo("muse-ember-1.1");
            assertThat(t.routingReason()).startsWith("LLM router:");
        });
        assertThat(view.finalAnswer()).contains("Yes, the web app is ready.");
        assertThat(humans.inbox(org.tenant(), org.user("sam"))).isEmpty();
        assertThat(org.query("""
                select (routing_decision -> 'usage' ->> 'input_tokens')::int as input_tokens
                from tasks where case_id = ? and depth = 0""", caseId))
                .singleElement().satisfies(row -> assertThat(row.get("input_tokens")).isEqualTo(100));
        // The model was asked for the reports of each node, never for nodes outside them.
        assertThat(routingRequests()).hasSize(2);
    }

    @Test
    void aDecisionRecordsTheCharterVersionsThatTheRouterSaw() {
        useRouterModel("muse-ember-1.1");
        org.run(jdbc -> org.node(jdbc, "vp_hidden", "ceo", "zoe"));   // unknown to SpiceDB: the router doesn't see it (ADR-0008)
        charter("ceo", 1);
        charter("ceo", 2);
        charter("vp_sales", 1);
        charter("vp_hidden", 1);
        routing = request -> {
            charter("vp_sales", 2);   // stored while the router thinks
            return delegate(Map.of("vp_sales", "Sales headcount?"), "Sales.");
        };

        UUID caseId = cases.ask(org.tenant(), org.user("maya"), org.id("ceo"), "Headcount?",
                new CaseLimits(1, 8, Duration.ofDays(1).toMillis(), HOUR.toMillis()));
        answer("sam", "Sales: 6.");

        assertThat(result(caseId).kind()).isEqualTo("answer");
        assertThat(versionsSeen(caseId, 0)).isEqualTo(Map.of(org.id("ceo").toString(), 2, org.id("vp_sales").toString(), 1));
        assertThat(versionsSeen(caseId, 1)).as("rules decide here, and they could see it too").isEqualTo(Map.of(org.id("vp_sales").toString(), 2));
    }

    private void charter(String node, int version) {
        org.run(jdbc -> jdbc.sql("insert into charter_versions (id, tenant_id, node_id, version, spec, summary) "
                + "select gen_random_uuid(), tenant_id, id, ?, '{}', 'Version ' || ? from nodes where id = ?")
                .params(version, version, org.id(node)).update());
    }

    private Map<String, Integer> versionsSeen(UUID caseId, int depth) {
        return org.query("""
                select seen.key, seen.value::int as version from tasks t, jsonb_each_text(t.routing_decision -> 'charters') seen
                where t.case_id = ? and t.depth = ?""", caseId, depth).stream()
                .collect(toMap(row -> (String) row.get("key"), row -> (Integer) row.get("version")));
    }

    @Test
    void aRouterModelCannotBypassTheHopCheck() {
        useRouterModel("muse-ember-1.1");
        org.run(jdbc -> org.node(jdbc, "vp_new", "ceo", "zoe"));   // unknown to SpiceDB: the hop check refuses it
        org.run(jdbc -> jdbc.sql("insert into charter_versions (id, tenant_id, node_id, version, spec, summary) "
                + "select gen_random_uuid(), tenant_id, id, 1, '{}', 'Plans the reorganisation.' from nodes where id = ?")
                .param(org.id("vp_new")).update());
        routing = request -> delegate(Map.of("vp_new", "Headcount?", "vp_sales", "Sales headcount?"), "Both.");

        UUID caseId = cases.ask(org.tenant(), org.user("maya"), org.id("ceo"), "Headcount?",
                new CaseLimits(1, 8, Duration.ofDays(1).toMillis(), HOUR.toMillis()));
        answer("sam", "Sales: 6.");

        assertThat(result(caseId).kind()).isEqualTo("answer");
        CaseView view = cases.view(org.tenant(), org.user("maya"), caseId);
        assertThat(view.tasks()).extracting(CaseView.TaskView::nodeTitle).containsExactlyInAnyOrder("ceo", "vp_sales");
        assertThat(view.tasks()).filteredOn(t -> t.nodeTitle().equals("ceo")).singleElement()
                .satisfies(t -> assertThat(t.routingReason()).doesNotContain("refused", "authorization"));
        assertThat(routingRequests()).as("the router never sees it, so its reason can't mention it").allSatisfy(request ->
                assertThat(request.input()).doesNotContain("vp_new", org.id("vp_new").toString(), "reorganisation"));
        assertThat(refusals(caseId)).containsExactly(org.id("vp_new").toString());
        assertThat(humans.inbox(org.tenant(), org.user("zoe"))).isEmpty();
    }

    @Test
    void aMisconfiguredRouterFallsBackToRulesAndSaysWhy() {
        useRouterModel("muse-ember-1.1");
        org.run(jdbc -> jdbc.sql("update llm_providers set secret_ref = 'env:MISSING_KEY'").update());

        UUID caseId = cases.ask(org.tenant(), org.user("priya"), org.id("vp_eng"), "Release blockers?",
                CaseLimits.defaults());
        answer("carol", "None on frontend.");

        // The agent uses the same broken provider, so it declines too; the human answer still arrives.
        assertThat(result(caseId).kind()).isEqualTo("partial");
        CaseView misconfigured = cases.view(org.tenant(), org.user("priya"), caseId);
        assertThat(misconfigured.finalAnswer()).contains("None on frontend.").doesNotContain("agent unavailable");
        assertThat(misconfigured.gaps()).containsExactly(
                new GapView("backend_bot", "declined", "agent unavailable (configuration)"));
        assertThat(routingRequests()).isEmpty();
        assertThat(cases.view(org.tenant(), org.user("priya"), caseId).tasks())
                .filteredOn(t -> t.nodeTitle().equals("vp_eng")).singleElement()
                .satisfies(t -> {
                    assertThat(t.router()).isEqualTo("rule-based-v0");
                    assertThat(t.routingReason()).startsWith("LLM router unavailable (configuration)")
                            .contains("asks all 2 direct reports");
                });
    }

    // ------------------------------------------------------------------ notifications (ADR-0020)

    @Test
    void aNotificationThatFailsDoesNotFailTheTaskThePersonCanStillAnswer() {
        failNotices = true;

        UUID caseId = cases.ask(org.tenant(), org.user("priya"), org.id("vp_eng"), "Release blockers?",
                CaseLimits.defaults());
        answer("carol", "None on frontend.");

        assertThat(result(caseId).kind()).isEqualTo("answer");
        assertThat(cases.view(org.tenant(), org.user("priya"), caseId).finalAnswer()).contains("None on frontend.");
    }

    @Test
    void aCaseAskedFromAChatTellsTheAskerHowItEndedWhereTheyAsked() {
        Map<String, String> dm = Map.of("provider", "slack", "team", "T1", "channel", "D1", "ts", "1700000000.000100");

        UUID caseId = cases.ask(org.tenant(), org.user("priya"), org.id("vp_eng"), "Release blockers?",
                CaseLimits.defaults(), dm);
        answer("carol", "None on frontend.");
        result(caseId);

        assertThat(org.query("select channel_ref ->> 'ts' as ts from cases where id = ?", caseId))
                .singleElement().satisfies(row -> assertThat(row.get("ts")).isEqualTo("1700000000.000100"));
        await(() -> !results.isEmpty(), "the asker's result");
        assertThat(results).singleElement().satisfies(notice -> {
            assertThat(notice.caseId()).isEqualTo(caseId);
            assertThat(notice.askerUserId()).isEqualTo(org.user("priya").value());
            assertThat(notice.status()).isEqualTo("answered");
            assertThat(notice.answer()).hasValueSatisfying(text -> assertThat(text).contains("None on frontend."));
            assertThat(notice.channelRef()).isEqualTo(dm);
        });
    }

    @Test
    void aCaseAskedThroughTheApiTellsNobody() {
        UUID caseId = cases.ask(org.tenant(), org.user("priya"), org.id("vp_eng"), "Release blockers?",
                CaseLimits.defaults());
        answer("carol", "None on frontend.");

        assertThat(result(caseId).kind()).isEqualTo("answer");
        assertThat(results).isEmpty();
    }

    @Test
    void aResultThatCannotBeDeliveredLeavesTheCaseAnswered() {
        failResults = true;

        UUID caseId = cases.ask(org.tenant(), org.user("priya"), org.id("vp_eng"), "Release blockers?",
                CaseLimits.defaults(), Map.of("provider", "slack", "team", "T1", "channel", "D1", "ts", "1.1"));
        answer("carol", "None on frontend.");

        assertThat(result(caseId).kind()).isEqualTo("answer");   // the workflow completes; it doesn't fail
        assertThat(org.query("select status from cases where id = ?", caseId)).singleElement()
                .satisfies(row -> assertThat(row.get("status")).isEqualTo("answered"));
    }

    // ------------------------------------------------------------------ LLM agents (ADR-0019)

    @Test
    void anAgentThatCannotAnswerFromItsCharterDeclinesAndTheParentSaysSo() {
        agent = request -> Map.of("answered", false, "answer", "", "confidence", 0, "claims", List.of(),
                "declineReason", "My charter does not cover release blockers.");

        UUID caseId = cases.ask(org.tenant(), org.user("priya"), org.id("vp_eng"), "Release blockers?",
                CaseLimits.defaults());
        answer("carol", "None on frontend.");

        assertThat(result(caseId).kind()).isEqualTo("partial");
        CaseView view = cases.view(org.tenant(), org.user("priya"), caseId);
        assertThat(view.tasks()).filteredOn(t -> t.nodeTitle().equals("backend_bot")).singleElement()
                .satisfies(t -> assertThat(t.state()).isEqualTo("declined"));
        assertThat(view.finalAnswer()).contains("None on frontend.");
        assertThat(view.gaps()).containsExactly(
                new GapView("backend_bot", "declined", "My charter does not cover release blockers."));
    }

    @Test
    void anAgentAnswersWithLowEffortFromItsCharterOrWithTheEffortItsBindingSets() {   // #30
        List<ReasoningEffort> efforts = new CopyOnWriteArrayList<>();
        agent = request -> {
            efforts.add(request.effort());
            return defaultAgentAnswer();
        };
        UUID first = cases.ask(org.tenant(), org.user("priya"), org.id("vp_eng"), "Is checkout ready?",
                CaseLimits.defaults());
        answer("carol", "None on frontend.");
        result(first);

        org.run(jdbc -> jdbc.sql("update node_bindings set reasoning_effort = 'high' where node_id = ?")
                .param(org.id("backend_bot")).update());
        UUID second = cases.ask(org.tenant(), org.user("priya"), org.id("vp_eng"), "Is checkout ready?",
                CaseLimits.defaults());
        answer("carol", "None on frontend.");
        result(second);

        assertThat(efforts).containsExactly(ReasoningEffort.LOW, ReasoningEffort.HIGH);
    }

    @Test
    void anAgentWhoseCharterCoversPartOfTheQuestionAnswersThatPartAndStoresTheRestAsGaps() {
        agent = request -> Map.of("answered", true, "answer", "The payment API passed load testing.",
                "confidence", 0.7, "declineReason", "", "gaps", List.of("the outcome of the accessibility review"),
                "claims", List.of(Map.of("text", "The payment API passed load testing.", "label", "internal",
                        "categories", List.of())));

        UUID caseId = cases.ask(org.tenant(), org.user("priya"), org.id("vp_eng"), "Is checkout ready?",
                CaseLimits.defaults());
        answer("carol", "None on frontend.");
        result(caseId);

        Map<String, Object> response = org.query("""
                select r.kind, r.answer, r.gaps::text as gaps, t.state from responses r join tasks t on t.id = r.task_id
                where t.case_id = ? and t.assignee_node_id = ?""", caseId, org.id("backend_bot")).getFirst();
        assertThat(response).containsEntry("kind", "partial").containsEntry("state", "submitted")
                .containsEntry("answer", "The payment API passed load testing.")
                .containsEntry("gaps", "[{\"node\": \"backend_bot\", \"text\": "
                        + "\"the outcome of the accessibility review\", \"reason\": \"not_covered\"}]");
    }

    @Test
    void anAgentProposingATopicAsACategoryStillAnswersAndKeepsOnlySensitivityCategories() {
        agent = request -> Map.of("answered", true, "answer", "Alice is on call; the budget is approved.",
                "confidence", 0.7, "declineReason", "", "claims", List.of(Map.of("text", "The budget is approved",
                        "label", "confidential", "categories", List.of("security", "finance", "financial"))));

        UUID caseId = cases.ask(org.tenant(), org.user("priya"), org.id("vp_eng"), "On call and budget?",
                CaseLimits.defaults());
        answer("carol", "None on frontend.");

        assertThat(result(caseId).kind()).isEqualTo("answer");
        assertThat(org.query("""
                select cl.categories::text as categories from claims cl join responses r on r.id = cl.response_id
                join tasks t on t.id = r.task_id where t.case_id = ? and t.assignee_node_id = ?""",
                caseId, org.id("backend_bot")))
                .extracting(row -> row.get("categories")).containsExactly("{financial}");
    }

    @Test
    void theCategoriesInCodeAreTheOnesTheDatabaseAccepts() {
        String constraint = (String) org.query("""
                select pg_get_constraintdef(oid) as def from pg_constraint where conname = 'claims_categories_check'
                """).getFirst().get("def");
        List<String> inDatabase = Pattern.compile("'([a-z_]+)'").matcher(constraint).results()
                .map(match -> match.group(1)).toList();

        assertThat(inDatabase).containsExactlyInAnyOrderElementsOf(ClaimDraft.CATEGORIES).isNotEmpty();
    }

    @Test
    void anAgentWithoutAModelDeclinesWithoutCallingAnyModel() {
        org.run(jdbc -> jdbc.sql("update llm_providers set default_model = null").update());

        UUID caseId = cases.ask(org.tenant(), org.user("priya"), org.id("vp_eng"), "Release blockers?",
                CaseLimits.defaults());
        answer("carol", "None on frontend.");

        assertThat(result(caseId).kind()).isEqualTo("partial");
        assertThat(model.requests()).isEmpty();
        assertThat(cases.view(org.tenant(), org.user("priya"), caseId).gaps()).containsExactly(
                new GapView("backend_bot", "declined", "agent unavailable: no model configured"));
    }

    // ------------------------------------------------------------------ agents with tools (ADR-0025 §1-3)

    @Test
    void anAgentUsesItsHoldersGrantWithTheirTokenAndEveryCallIsRecorded() {
        givenGitHubGrantedBy("zoe", "zoe", tokenOf("zoe"));
        model.toolTurns(conversation -> conversation.exchanges().isEmpty()
                ? FakeLlmClient.calling(
                        new LlmToolCall("c1", "list_issues", "{}", Optional.of(Map.of("owner", "acme", "repo", "payments-api"))),
                        new LlmToolCall("c2", "list_issues", "{}", Optional.of(Map.of("owner", "acme", "repo", "hr-data"))))
                : FakeLlmClient.done());
        agent = request -> Map.of("answered", true, "answer", "A security issue is open.", "confidence", 0.7,
                "declineReason", "", "gaps", List.of(), "claims", List.of(Map.of("text", "A security issue is open (#42).",
                        "label", "internal", "categories", List.of(),
                        "evidence", List.of(Map.of("call", 1, "quote", "Card numbers logged")))));

        UUID caseId = cases.ask(org.tenant(), org.user("priya"), org.id("vp_eng"), "Is checkout ready?",
                CaseLimits.defaults());
        answer("carol", "None on frontend.");
        result(caseId);

        assertThat(tools.calls()).singleElement().satisfies(call -> {
            assertThat(call.token()).isEqualTo("github_pat_zoe");
            assertThat(call.arguments()).containsEntry("repo", "payments-api");
        });
        assertThat(tools.serversOpened()).as("asks GitHub for tools that only read").allSatisfy(server ->
                assertThat(server.headers()).containsEntry("X-MCP-Readonly", "true"));
        assertThat(tools.openSessions()).isZero();
        assertThat(org.query("""
                select tc.ordinal, tc.tool, tc.arguments ->> 'repo' as repo, tc.outcome, tc.fetched_as_user_id,
                       tc.output, tc.label, coalesce(tc.scope ->> 'repo', 'none') as scope
                from tool_calls tc join tasks t on t.id = tc.task_id
                where t.case_id = ? order by tc.ordinal""", caseId))
                .extracting(row -> List.of(row.get("ordinal"), row.get("tool"), row.get("repo"), row.get("outcome"),
                        String.valueOf(row.get("fetched_as_user_id")), row.get("output"), row.get("label"),
                        row.get("scope")))
                .containsExactly(
                        List.of(1, "list_issues", "payments-api", "ok", org.id("zoe").toString(), ISSUES,
                                "confidential", "payments-api"),
                        List.of(2, "list_issues", "hr-data", "refused", "null", "", "confidential", "none"));
        UUID callId = (UUID) org.query("select tc.id from tool_calls tc join tasks t on t.id = tc.task_id"
                + " where t.case_id = ? and tc.ordinal = 1", caseId).getFirst().get("id");
        assertThat(org.query("""
                select cl.label, cl.sources::text as sources from claims cl join responses r on r.id = cl.response_id
                join tasks t on t.id = r.task_id
                where t.case_id = ? and t.assignee_node_id = ? and r.status = 'superseded'""",
                caseId, org.id("backend_bot"))).as("on the held draft").singleElement().satisfies(row -> {
                    assertThat(row.get("label")).isEqualTo("confidential");
                    assertThat((String) row.get("sources")).contains("\"toolCallId\": \"" + callId + "\"")
                            .contains("\"server\": \"GitHub\"");
                });
    }

    @Test
    void anAgentNodeWithoutAHolderGetsNoTools() {
        givenGitHubGrantedBy("zoe", "zoe", tokenOf("zoe"));
        org.run(jdbc -> jdbc.sql("update node_assignments set ends_at = now() where node_id = ?")
                .param(org.id("backend_bot")).update());

        assertAnsweredFromTheCharterOnly();
    }

    @Test
    void aGrantMadeByAnyoneButTheCurrentHolderIsIgnoredEvenWithTheirOwnToken() {
        givenGitHubGrantedBy("sam", "sam", tokenOf("sam"));   // sam isn't backend_bot's holder; zoe is

        assertAnsweredFromTheCharterOnly();
    }

    @Test
    void aHolderWithoutACredentialOrWhoseSecretIsMissingGetsNoTools() {
        givenGitHubGrantedBy("zoe", "zoe", "env:ORGASK_TOOL_NOT_SET_" + org.tenant().value().toString().replace("-", "").toUpperCase(java.util.Locale.ROOT));

        assertAnsweredFromTheCharterOnly();
    }

    @Test
    void aServerThatTakesNoUserTokensIsLeftOutWhateverElseIsWrongWithIt() {
        givenGitHubGrantedBy("zoe", "zoe", tokenOf("zoe"));
        org.run(jdbc -> jdbc.sql("""
                        update mcp_servers set auth_kind = 'static_secret', secret_ref = 'env:X', config = '{"headers": {"X-Toolsets": null}}' where id = ?""")
                .param(org.id("github")).update());

        assertAnsweredFromTheCharterOnly();
    }

    @Test
    void aCredentialNamingAnyOtherEnvironmentVariableIsNeverResolved() {   // review finding: no server secrets out
        String name = "DATABASE_PASSWORD_" + org.tenant().value().toString().replace("-", "").toUpperCase(java.util.Locale.ROOT);
        secrets.put(name, "server-secret");
        givenGitHubGrantedBy("zoe", "zoe", "env:" + name);   // a row written before the rule, or by SQL

        assertAnsweredFromTheCharterOnly();
        assertThat(tools.calls()).noneMatch(c -> c.token().equals("server-secret"));
    }

    @Test
    void aDelegateOfTheNodeIsNotItsHolderForTools() {
        givenGitHubGrantedBy("zoe", "zoe", tokenOf("zoe"));
        org.run(jdbc -> {
            jdbc.sql("update node_assignments set ends_at = now() where node_id = ?").param(org.id("backend_bot")).update();
            jdbc.sql("""
                            insert into node_assignments (id, tenant_id, node_id, user_id, kind, starts_at, ends_at)
                            values (?, ?, ?, ?, 'delegate', now() - interval '1 day', now() + interval '7 days')""")
                    .params(Uuid7.generate(), org.tenant().value(), org.id("backend_bot"), org.id("zoe")).update();
        });

        assertAnsweredFromTheCharterOnly();
    }

    // ------------------------------------------------------------------ tool data held for its holder (ADR-0025 §4)

    @Test
    void aToolBasedClaimWaitsForItsHolderWhoApprovesItClaimByClaim() {
        UUID caseId = askWithAToolClaim();
        UUID review = awaitReview(caseId, "zoe");

        Map<String, Object> hold = backendHold(caseId);
        assertThat(hold).containsEntry("triggered", "{tool_data}").containsEntry("on_timeout", "withhold_held")
                .containsEntry("state", "awaiting_review");
        assertThat(heldClaims(caseId)).extracting(row -> row.get("text"))
                .containsExactly("Alice is on call this week.", "A security issue is open (#42).");
        assertThat(org.query("select ordinal, quote from claim_evidence where claim_id = ?", heldClaimId(caseId)))
                .as("the quote the review shows").singleElement()
                .satisfies(row -> assertThat(row).containsEntry("ordinal", 1).containsEntry("quote", "Card numbers logged"));
        assertThat(org.query("select status from cases where id = ?", caseId).getFirst()).containsEntry("status", "open");
        assertThat(cases.view(org.tenant(), org.user("priya"), caseId).toString()).as("nothing held shows above")
                .doesNotContain("#42").doesNotContain("card numbers").doesNotContain("Alice is on call");

        decide(caseId, "zoe", review, Map.of(heldClaimId(caseId), new String[] {"approve", null},
                charterClaimId(caseId), new String[] {"approve", null}));

        assertThat(result(caseId).kind()).isEqualTo("answer");
        assertThat(cases.view(org.tenant(), org.user("priya"), caseId).finalAnswer())
                .contains("A security issue is open (#42). (backend_bot, via GitHub)")
                .contains("Alice is on call this week. (backend_bot)")
                .doesNotContain("card numbers in acme/payments-api");
        assertThat(backendHold(caseId)).containsEntry("state", "resolved").containsEntry("decision", "per_claim")
                .containsEntry("decided_by", org.id("zoe"));
        assertThat(org.query("select action, text from hold_claim_decisions where hold_id = ?", backendHold(caseId).get("id")))
                .hasSize(2).allSatisfy(row -> assertThat(row).containsEntry("action", "approve"));
    }

    @Test
    void aRewriteGoesUpInsteadOfTheClaimAndTheDetailsStayBehind() {
        UUID caseId = askWithAToolClaim();
        UUID review = awaitReview(caseId, "zoe");

        decide(caseId, "zoe", review, Map.of(heldClaimId(caseId), new String[] {"rewrite", "Not ready: one security fix is open."},
                charterClaimId(caseId), new String[] {"approve", null}));

        assertThat(result(caseId).kind()).isEqualTo("answer");
        assertThat(cases.view(org.tenant(), org.user("priya"), caseId).finalAnswer())
                .contains("Not ready: one security fix is open. (backend_bot, via GitHub)")
                .doesNotContain("#42").doesNotContain("payments-api");
        assertThat(org.query("""
                select cl.label from claims cl join responses r on r.id = cl.response_id join tasks t on t.id = r.task_id
                where t.case_id = ? and t.assignee_node_id = ? and r.status = 'submitted' and cl.text like 'Not ready%'""",
                caseId, org.id("backend_bot"))).singleElement().satisfies(row ->
                        assertThat(row).as("the label is kept").containsEntry("label", "confidential"));
    }

    @Test
    void withNoDecisionTheHolderIsRemindedNobodyElseIsAskedAndTheClaimIsWithheld() {
        UUID caseId = askWithAToolClaim();
        UUID review = awaitReview(caseId, "zoe");

        temporal.sleep(HOUR.plusMinutes(1));
        await(() -> notices.stream().anyMatch(n -> n.requestId().equals(review) && n.reminder()), "reminder sent");
        assertThat(backendHold(caseId)).as("a reminder isn't an escalation (#14)").containsEntry("state", "awaiting_review");
        temporal.sleep(HOUR.plusMinutes(1));
        assertThat(backendHold(caseId)).as("a tool hold is never escalated (ADR-0025 §4, #14)")
                .containsEntry("state", "awaiting_review");

        assertThat(org.query("""
                select h.recipient_user_id from hitl_requests h join tasks t on t.id = h.task_id
                where t.case_id = ? and t.assignee_node_id = ?""", caseId, org.id("backend_bot")))
                .as("never escalated: nobody else may see what zoe's token read")
                .extracting(row -> row.get("recipient_user_id")).containsExactly(org.id("zoe"));

        assertThat(result(caseId).kind()).isEqualTo("partial");
        CaseView view = cases.view(org.tenant(), org.user("priya"), caseId);
        assertThat(view.finalAnswer()).as("nothing from backend_bot: every statement waited (Q18)")
                .doesNotContain("Alice is on call this week.").doesNotContain("#42").doesNotContain("card numbers");
        assertThat(view.gaps()).contains(new GapView("backend_bot", "withheld", "2 statements not reviewed before the deadline, so withheld"));
        assertThat(backendHold(caseId)).containsEntry("state", "released");
    }

    @Test
    void onlyTheHolderWhoseTokenFetchedTheDataMayDecideAndOnlyClaimByClaim() {
        UUID caseId = askWithAToolClaim();
        UUID review = awaitReview(caseId, "zoe");
        UUID claim = heldClaimId(caseId);

        // Past the service: the workflow's activity refuses these too.
        forge(caseId, "priya", review, Map.of(claim, new String[] {"approve", null}));          // not the recipient
        signal(caseId, new ReviewDecision(review, org.id("zoe"), ReviewDecision.APPROVE, null)); // whole-answer
        forge(caseId, "zoe", review, Map.of(UUID.randomUUID(), new String[] {"approve", null}));  // not held

        assertThat(result(caseId).kind()).isEqualTo("partial");
        assertThat(cases.view(org.tenant(), org.user("priya"), caseId).finalAnswer()).doesNotContain("#42");
        assertThat(backendHold(caseId)).containsEntry("state", "released").containsEntry("decided_by", null);
    }

    @Test
    void aHolderWhoLeftTheNodeMidHoldCanNoLongerDecideAndTheClaimIsWithheld() {
        UUID caseId = askWithAToolClaim();
        UUID review = awaitReview(caseId, "zoe");
        org.run(jdbc -> jdbc.sql("update node_assignments set ends_at = now() where node_id = ? and user_id = ?")
                .params(org.id("backend_bot"), org.id("zoe")).update());

        decide(caseId, "zoe", review, Map.of(heldClaimId(caseId), new String[] {"approve", null}));

        assertThat(result(caseId).kind()).isEqualTo("partial");
        assertThat(cases.view(org.tenant(), org.user("priya"), caseId).finalAnswer()).doesNotContain("#42");
        assertThat(backendHold(caseId)).containsEntry("state", "released");
    }

    @Test
    void theAgentsSuggestedSummaryIsKeptOnTheHeldDraftAndNeverGoesUpUnchosen() {   // ADR-0025 §8b
        UUID caseId = askWithAToolClaim();
        UUID review = awaitReview(caseId, "zoe");

        assertThat(org.query("select safe_summary from claims where id = ?", heldClaimId(caseId)).getFirst())
                .containsEntry("safe_summary", "One security issue is open.");

        decide(caseId, "zoe", review, Map.of(heldClaimId(caseId), new String[] {"approve", null},
                charterClaimId(caseId), new String[] {"approve", null}));

        assertThat(result(caseId).kind()).isEqualTo("answer");
        assertThat(cases.view(org.tenant(), org.user("priya"), caseId).finalAnswer())
                .contains("#42").doesNotContain("One security issue is open.");
        assertThat(org.query("""
                select count(*) as n from claims c join responses r on r.id = c.response_id
                join tasks t on t.id = r.task_id
                where t.case_id = ? and r.status = 'submitted' and c.safe_summary is not null""", caseId).getFirst())
                .as("what went up carries no summary").containsEntry("n", 0L);
    }

    @Test
    void theReviewGroupsHeldClaimsBySourceOffersSummariesAndSaysWhereTheyGo() {   // ADR-0025 §8, AC18, AC23-24
        UUID caseId = askWithAToolClaim();
        UUID review = awaitReview(caseId, "zoe");

        ReviewView view = humans.review(org.tenant(), org.user("zoe"), review);

        assertThat(view.groups()).extracting(ReviewView.Group::id, ReviewView.Group::label, ReviewView.Group::claimIds,
                ReviewView.Group::withSummary).containsExactly(
                        tuple("g1", "No source cited", List.of(charterClaimId(caseId)), 0),   // held too (Q18)
                        tuple("g2", "GitHub · acme/payments-api", List.of(heldClaimId(caseId)), 1));
        assertThat(view.claims()).extracting(ReviewView.Claim::text, ReviewView.Claim::groupId, ReviewView.Claim::summary)
                .containsExactly(tuple("Alice is on call this week.", "g1", null),
                        tuple("A security issue is open (#42).", "g2", "One security issue is open."));
        assertThat(view.goesUpTo().positions()).containsExactly("vp_eng");
        assertThat(view.goesUpTo().asker()).isEqualTo("priya");
    }

    @Test
    void sendingAGroupsSummaryReleasesTheSummaryInsteadOfTheStatement() {   // AC20
        UUID caseId = askWithAToolClaim();
        UUID review = awaitReview(caseId, "zoe");

        humans.decideClaims(org.tenant(), org.user("zoe"), review, Map.of("g1", "approve", "g2", "summary"), List.of());

        assertThat(result(caseId).kind()).isEqualTo("answer");
        assertThat(cases.view(org.tenant(), org.user("priya"), caseId).finalAnswer())
                .contains("One security issue is open.").doesNotContain("#42");
        assertThat(org.query("select action, text from hold_claim_decisions where hold_id = ? and claim_id = ?",
                backendHold(caseId).get("id"), heldClaimId(caseId))).singleElement()
                .satisfies(row -> assertThat(row).containsEntry("action", "rewrite")
                        .containsEntry("text", "One security issue is open."));
    }

    @Test
    void aClaimsOwnActionOverridesItsGroupAndBadGroupDecisionsAreRefused() {   // AC19, AC21
        UUID caseId = askWithAToolClaim();
        UUID review = awaitReview(caseId, "zoe");
        UUID claim = heldClaimId(caseId);

        for (Map<String, String> bad : List.of(Map.of("g9", "approve"), Map.of("g2", "rewrite"))) {
            assertThatThrownBy(() -> humans.decideClaims(org.tenant(), org.user("zoe"), review, bad, List.of()))
                    .as(bad.toString()).isInstanceOf(IllegalArgumentException.class);
        }
        humans.decideClaims(org.tenant(), org.user("zoe"), review, Map.of("g1", "approve", "g2", "withhold"),
                List.of(new ClaimAction(claim, "approve", null)));

        assertThat(result(caseId).kind()).isEqualTo("answer");
        assertThat(cases.view(org.tenant(), org.user("priya"), caseId).finalAnswer()).contains("#42");
    }

    @Test
    void theReviewShowsEachHeldClaimWithItsEvidenceToTheHolderOnly() {
        UUID caseId = askWithAToolClaim();
        UUID review = awaitReview(caseId, "zoe");

        ReviewView view = humans.review(org.tenant(), org.user("zoe"), review);

        assertThat(view.perClaim()).isTrue();
        assertThat(view.claims()).extracting(ReviewView.Claim::text, ReviewView.Claim::held).containsExactly(
                tuple("Alice is on call this week.", true), tuple("A security issue is open (#42).", true));
        assertThat(view.claims().get(1).evidence()).singleElement().satisfies(evidence -> {
            assertThat(evidence.server()).isEqualTo("GitHub");
            assertThat(evidence.tool()).isEqualTo("list_issues");
            assertThat(evidence.arguments()).contains("payments-api");
            assertThat(evidence.quote()).isEqualTo("Card numbers logged");
        });
        assertThat(view.claims().getFirst().evidence()).isEmpty();
        assertThat(view.toString()).as("never the agent's own text").doesNotContain("card numbers in acme");
        for (String person : List.of("priya", "maya")) {
            assertThatThrownBy(() -> humans.review(org.tenant(), org.user(person), review))
                    .isInstanceOf(NotFoundException.class);
        }
    }

    @Test
    void aToolReviewIsDecidedClaimByClaimAndEveryActionIsChecked() {
        UUID caseId = askWithAToolClaim();
        UUID review = awaitReview(caseId, "zoe");
        UUID claim = heldClaimId(caseId);
        UUID charter = charterClaimId(caseId);

        assertThatThrownBy(() -> humans.approve(org.tenant(), org.user("zoe"), review))
                .isInstanceOf(ConflictException.class).hasMessageContaining("claim by claim");
        assertThatThrownBy(() -> humans.rewrite(org.tenant(), org.user("zoe"), review, "All good."))
                .isInstanceOf(ConflictException.class);
        for (List<ClaimAction> bad : List.of(
                List.<ClaimAction>of(),
                List.of(new ClaimAction(UUID.randomUUID(), "approve", null)),
                List.of(new ClaimAction(claim, "publish", null)),
                List.of(new ClaimAction(claim, "rewrite", " ")),
                List.of(new ClaimAction(claim, "approve", "text")),
                List.of(new ClaimAction(claim, "approve", null), new ClaimAction(claim, "withhold", null)))) {
            assertThatThrownBy(() -> humans.decideClaims(org.tenant(), org.user("zoe"), review, bad))
                    .as(bad.toString()).isInstanceOf(IllegalArgumentException.class);
        }
        assertThatThrownBy(() -> humans.decideClaims(org.tenant(), org.user("priya"), review,
                List.of(new ClaimAction(claim, "approve", null)))).isInstanceOf(NotFoundException.class);

        humans.decideClaims(org.tenant(), org.user("zoe"), review, List.of(new ClaimAction(claim, "withhold", null),
                new ClaimAction(charter, "approve", null)));

        assertThat(result(caseId).kind()).isEqualTo("partial");
        assertThat(backendHold(caseId)).containsEntry("state", "resolved").containsEntry("decided_by", org.id("zoe"));
        assertThat(org.query("""
                select details ->> 'approved' as approved, details ->> 'rewritten' as rewritten,
                       details ->> 'withheld' as withheld, details::text as details
                from audit_events where action = 'hold.resolved' and object_id = ?""", backendHold(caseId).get("id")))
                .singleElement().satisfies(row -> {
                    assertThat(row).containsEntry("approved", "1").containsEntry("rewritten", "0")
                            .containsEntry("withheld", "1");
                    assertThat((String) row.get("details")).as("counts, never the statements").doesNotContain("#42");
                });
    }

    @Test
    void everyHeldClaimCanBeDecidedAtOnceAsSlackDoes() {
        UUID caseId = askWithAToolClaim();
        UUID review = awaitReview(caseId, "zoe");

        assertThatThrownBy(() -> humans.decideAllClaims(org.tenant(), org.user("zoe"), review, "rewrite"))
                .as("a rewrite needs a text per statement").isInstanceOf(IllegalArgumentException.class);
        humans.decideAllClaims(org.tenant(), org.user("zoe"), review, "approve");

        assertThat(result(caseId).kind()).isEqualTo("answer");
        assertThat(cases.view(org.tenant(), org.user("priya"), caseId).finalAnswer()).contains("#42");
    }

    @Test
    void anOrdinaryHoldIsNotDecidedClaimByClaim() {
        UUID caseId = conflictAtVpEng(new CaseLimits(4, 8, Duration.ofDays(1).toMillis(), HOUR.toMillis()));
        UUID review = awaitReview(caseId, "priya");

        assertThat(humans.review(org.tenant(), org.user("priya"), review).perClaim()).isFalse();
        assertThat(humans.review(org.tenant(), org.user("priya"), review).goesUpTo())
                .as("only a tool review names the asker (ADR-0025 §8c)").isNull();
        assertThatThrownBy(() -> humans.decideClaims(org.tenant(), org.user("priya"), review,
                List.of(new ClaimAction(UUID.randomUUID(), "approve", null)))).isInstanceOf(ConflictException.class);
    }

    @Test
    void anAnswerAfterAToolReturnedDataIsHeldEvenIfNoClaimCitesIt() {   // Q18, decided 2026-12-26
        givenGitHubGrantedBy("zoe", "zoe", tokenOf("zoe"));
        model.toolTurns(conversation -> conversation.exchanges().isEmpty()
                ? FakeLlmClient.calling(new LlmToolCall("c1", "list_issues", "{}",
                        Optional.of(Map.of("owner", "acme", "repo", "payments-api"))))
                : FakeLlmClient.done());
        agent = request -> Map.of("answered", true, "answer", "Card numbers are logged; Alice is on call.",
                "confidence", 0.7, "declineReason", "", "gaps", List.of(), "claims", List.of(Map.of(
                        "text", "Card numbers are logged in debug mode.", "label", "internal", "categories", List.of(),
                        "evidence", List.of())));

        UUID caseId = cases.ask(org.tenant(), org.user("priya"), org.id("vp_eng"), "Who is on call?",
                new CaseLimits(4, 8, Duration.ofDays(1).toMillis(), HOUR.toMillis()));
        answer("carol", "None on frontend.");

        assertThat(awaitInbox("zoe").kind()).isEqualTo("review");
        assertThat(backendHold(caseId).get("triggered")).isEqualTo("{tool_data}");
        assertThat(heldClaims(caseId)).extracting(row -> row.get("text"))
                .as("uncited, and held all the same").containsExactly("Card numbers are logged in debug mode.");
        temporal.sleep(Duration.ofDays(1));
        assertThat(result(caseId).kind()).isEqualTo("partial");
        assertThat(cases.view(org.tenant(), org.user("priya"), caseId).finalAnswer())
                .doesNotContainIgnoringCase("card numbers");
    }

    @Test
    void everyStatementOfAnAnswerBuiltOnToolDataIsHeldCitedOrNot() {   // Q18
        UUID caseId = askWithAToolClaim();
        awaitInbox("zoe");

        assertThat(heldClaims(caseId)).extracting(row -> row.get("text"))
                .containsExactly("Alice is on call this week.", "A security issue is open (#42).");
    }

    @Test
    void anAnswerWhoseToolCallsReturnedNoDataGoesUpAtOnce() {   // Q18: refused or timed out, nothing was read
        givenGitHubGrantedBy("zoe", "zoe", tokenOf("zoe"));
        model.toolTurns(conversation -> conversation.exchanges().isEmpty()
                ? FakeLlmClient.calling(new LlmToolCall("c1", "list_issues", "{}",
                        Optional.of(Map.of("owner", "acme", "repo", "hr-data"))))
                : FakeLlmClient.done());
        agent = request -> Map.of("answered", true, "answer", "Alice is on call.", "confidence", 0.7,
                "declineReason", "", "gaps", List.of(), "claims", List.of(Map.of("text", "Alice is on call this week.",
                        "label", "internal", "categories", List.of(), "evidence", List.of())));

        UUID caseId = cases.ask(org.tenant(), org.user("priya"), org.id("vp_eng"), "Who is on call?",
                CaseLimits.defaults());
        answer("carol", "None on frontend.");

        assertThat(result(caseId).kind()).isEqualTo("answer");
        assertThat(org.query("select count(*) as n from holds h join tasks t on t.id = h.task_id where t.case_id = ?",
                caseId).getFirst().get("n")).isEqualTo(0L);
    }

    // ------------------------------------------------------------------ hybrid nodes with tools (ADR-0025 §4)

    @Test
    void approvingAHybridDraftApprovesItsToolClaims() {
        UUID caseId = askHybridWithAToolClaim();
        HumanTaskView request = awaitInbox("carol");
        assertThat(request.kind()).isEqualTo("approve_draft");
        assertThat(humans.draft(org.tenant(), org.user("carol"), request.requestId()).claims())
                .extracting(DraftView.Claim::text, claim -> claim.evidence().stream().map(EvidenceView::quote).toList())
                .containsExactly(tuple("The checkout UI is done.", List.of()),
                        tuple("A security issue is open (#42).", List.of("Card numbers logged")));
        assertThat(org.query("select count(*) as n from claim_evidence e join claims c on c.id = e.claim_id"
                + " where c.response_id = ?", draftOf(request.requestId()).get("id")).getFirst().get("n"))
                .as("the draft keeps its quotes for the review").isEqualTo(1L);

        humans.approve(org.tenant(), org.user("carol"), request.requestId());

        assertThat(result(caseId).kind()).isEqualTo("answer");
        assertThat(cases.view(org.tenant(), org.user("priya"), caseId).finalAnswer())
                .as("the draft goes up as carol approved it (ADR-0023 §2)").contains("Issue #42");
    }

    @Test
    void anUnapprovedHybridDraftBuiltOnToolDataSendsNothingUpAndIsNeverEscalated() {   // Q18
        UUID caseId = askHybridWithAToolClaim();
        HumanTaskView request = awaitInbox("carol");

        temporal.sleep(HOUR.plusMinutes(1));
        await(() -> notices.stream().anyMatch(n -> n.requestId().equals(request.requestId()) && n.reminder()),
                "reminder sent");
        temporal.sleep(HOUR.plusMinutes(1));
        assertThat(org.query("""
                select h.recipient_user_id from hitl_requests h join tasks t on t.id = h.task_id
                where t.case_id = ? and t.assignee_node_id = ?""", caseId, org.id("frontend_lead")))
                .as("priya never sees what carol's token read").extracting(row -> row.get("recipient_user_id"))
                .containsExactly(org.id("carol"));

        assertThat(result(caseId).kind()).isEqualTo("partial");
        CaseView view = cases.view(org.tenant(), org.user("priya"), caseId);
        assertThat(view.finalAnswer()).doesNotContain("The checkout UI is done.")
                .doesNotContain("#42").doesNotContain("card numbers");
        assertThat(view.gaps()).contains(new GapView("frontend_lead", "withheld", "2 statements not reviewed before the deadline, so withheld"));
    }

    @Test
    void aHolderWhoLeftTheNodeCanNoLongerApproveAHybridDraftWithToolClaims() {
        UUID caseId = askHybridWithAToolClaim();
        HumanTaskView request = awaitInbox("carol");
        org.run(jdbc -> jdbc.sql("update node_assignments set ends_at = now() where node_id = ? and user_id = ?")
                .params(org.id("frontend_lead"), org.id("carol")).update());

        catchThrowable(() -> humans.approve(org.tenant(), org.user("carol"), request.requestId()));

        assertThat(result(caseId).kind()).isEqualTo("partial");
        assertThat(cases.view(org.tenant(), org.user("priya"), caseId).finalAnswer()).doesNotContain("#42");
    }

    @Test
    void aFileInUtf16IsStoredQuotedAndItsClaimsAreHeld() {   // #52: Postgres refuses its zero characters
        tools.server("GitHub", List.of(FakeToolGateway.tool("list_issues", "owner", "repo", "state")),
                (name, arguments) -> FakeToolGateway.ok(ISSUES.replaceAll("(?s).", "$0\0")));

        UUID caseId = askWithAToolClaim();

        await(() -> org.query("select 1 from holds h join tasks t on t.id = h.task_id where t.case_id = ?", caseId)
                .size() == 1, "the claims from the file wait for zoe");
        assertThat(org.query("select tc.output from tool_calls tc join tasks t on t.id = tc.task_id where t.case_id = ?",
                caseId)).singleElement().satisfies(row -> assertThat(row.get("output")).isEqualTo(ISSUES));
        assertThat(org.query("""
                select e.quote from claim_evidence e join tool_calls tc on tc.id = e.tool_call_id
                join tasks t on t.id = tc.task_id where t.case_id = ?""", caseId))
                .extracting(row -> row.get("quote")).containsExactly("Card numbers logged");
    }

    @Test
    void aHybridDraftWhoseToolReadNothingEscalatesAsUsual() {   // review finding: no tool data, no reason to stop
        tools.server("GitHub", List.of(FakeToolGateway.tool("list_issues", "owner", "repo", "state")),
                (name, arguments) -> new ToolCallResult(ToolCallResult.Outcome.TIMED_OUT, ""));
        UUID caseId = askHybridWithAToolClaimCitingNothing();
        HumanTaskView request = awaitInbox("carol");
        assertThat(request.kind()).isEqualTo("approve_draft");

        temporal.sleep(HOUR.plusMinutes(1));
        temporal.sleep(HOUR.plusMinutes(1));

        await(() -> org.query("""
                select 1 from hitl_requests h join tasks t on t.id = h.task_id
                where t.case_id = ? and t.assignee_node_id = ? and h.recipient_user_id = ?""",
                caseId, org.id("frontend_lead"), org.id("maya")).size() == 1,
                "escalated past priya, who asked (#22), to maya");
    }

    /** frontend_lead is hybrid at L2 with GitHub granted by carol; its agent calls a tool and cites nothing. */
    private UUID askHybridWithAToolClaimCitingNothing() {
        hybrid("frontend_lead", 2);
        givenGitHubOn("frontend_lead", "carol", "carol", tokenOf("carol"));
        model.toolTurns(conversation -> conversation.exchanges().isEmpty()
                ? FakeLlmClient.calling(new LlmToolCall("c1", "list_issues", "{}",
                        Optional.of(Map.of("owner", "acme", "repo", "payments-api"))))
                : FakeLlmClient.done());
        agent = request -> !request.input().contains("frontend_lead") ? defaultAgentAnswer() : Map.of("answered", true,
                "answer", "The checkout UI is done.", "confidence", 0.7, "declineReason", "", "gaps", List.of(),
                "claims", List.of(Map.of("text", "The checkout UI is done.", "label", "internal",
                        "categories", List.of(), "evidence", List.of())));
        return cases.ask(org.tenant(), org.user("priya"), org.id("vp_eng"), "Is checkout ready?",
                new CaseLimits(4, 8, Duration.ofDays(1).toMillis(), HOUR.toMillis()));
    }

    /** frontend_lead is hybrid at L2 with GitHub granted by carol; its agent drafts a charter and a tool claim. */
    private UUID askHybridWithAToolClaim() {
        hybrid("frontend_lead", 2);
        givenGitHubOn("frontend_lead", "carol", "carol", tokenOf("carol"));
        model.toolTurns(conversation -> conversation.exchanges().isEmpty()
                ? FakeLlmClient.calling(new LlmToolCall("c1", "list_issues", "{}",
                        Optional.of(Map.of("owner", "acme", "repo", "payments-api"))))
                : FakeLlmClient.done());
        agent = request -> !request.input().contains("frontend_lead") ? defaultAgentAnswer() : Map.of("answered", true,
                "answer", "The checkout UI is done. Issue #42: card numbers in acme/payments-api logs.",
                "confidence", 0.7, "declineReason", "", "gaps", List.of(), "claims", List.of(
                        Map.of("text", "The checkout UI is done.", "label", "internal", "categories", List.of(),
                                "evidence", List.of()),
                        Map.of("text", "A security issue is open (#42).", "label", "internal", "categories", List.of(),
                                "evidence", List.of(Map.of("call", 1, "quote", "Card numbers logged")))));
        return cases.ask(org.tenant(), org.user("priya"), org.id("vp_eng"), "Is checkout ready?",
                new CaseLimits(4, 8, Duration.ofDays(1).toMillis(), HOUR.toMillis()));
    }

    /** backend_bot (held by zoe, GitHub granted) answers with a charter claim and a claim citing call 1. */
    private UUID askWithAToolClaim() {
        givenGitHubGrantedBy("zoe", "zoe", tokenOf("zoe"));
        model.toolTurns(conversation -> conversation.exchanges().isEmpty()
                ? FakeLlmClient.calling(new LlmToolCall("c1", "list_issues", "{}",
                        Optional.of(Map.of("owner", "acme", "repo", "payments-api"))))
                : FakeLlmClient.done());
        agent = request -> Map.of("answered", true,
                "answer", "Alice is on call. Issue #42: card numbers in acme/payments-api logs.", "confidence", 0.7,
                "declineReason", "", "gaps", List.of(), "claims", List.of(
                        Map.of("text", "Alice is on call this week.", "label", "internal", "categories", List.of(),
                                "evidence", List.of()),
                        Map.of("text", "A security issue is open (#42).", "label", "internal", "categories", List.of(),
                                "evidence", List.of(Map.of("call", 1, "quote", "Card numbers logged")),
                                "summary", "One security issue is open.")));
        UUID caseId = cases.ask(org.tenant(), org.user("priya"), org.id("vp_eng"), "Is checkout ready?",
                new CaseLimits(4, 8, Duration.ofDays(1).toMillis(), HOUR.toMillis()));
        answer("carol", "None on frontend.");
        return caseId;
    }

    private Map<String, Object> backendHold(UUID caseId) {
        return org.query("""
                select h.id, h.triggered::text as triggered, h.on_timeout, h.state, h.decision, h.decided_by
                from holds h join tasks t on t.id = h.task_id where t.case_id = ? and t.assignee_node_id = ?""",
                caseId, org.id("backend_bot")).getFirst();
    }

    private List<Map<String, Object>> heldClaims(UUID caseId) {
        return org.query("""
                select c.id, c.text from holds h join tasks t on t.id = h.task_id
                join claims c on c.id = any (h.held_claim_ids)
                where t.case_id = ? and t.assignee_node_id = ? order by c.ordinal""", caseId, org.id("backend_bot"));
    }

    /** The held claim that cites the tool call (askWithAToolClaim's second claim). */
    private UUID heldClaimId(UUID caseId) {
        return (UUID) heldClaims(caseId).get(1).get("id");
    }

    /** The held claim from the charter alone, held too because a tool returned data (Q18). */
    private UUID charterClaimId(UUID caseId) {
        return (UUID) heldClaims(caseId).getFirst().get("id");
    }

    /** Decides claim by claim through the review service, as the API does. */
    private void decide(UUID caseId, String person, UUID requestId, Map<UUID, String[]> actions) {
        humans.decideClaims(org.tenant(), org.user(person), requestId, actions.entrySet().stream()
                .map(e -> new ClaimAction(e.getKey(), e.getValue()[0], e.getValue()[1])).toList());
    }

    /** Signals a per-claim decision straight to backend_bot's task, past the service's checks. */
    private void forge(UUID caseId, String person, UUID requestId, Map<UUID, String[]> actions) {
        signal(caseId, new ReviewDecision(requestId, org.id(person), ReviewDecision.PER_CLAIM, null,
                actions.entrySet().stream()
                        .map(e -> new ReviewDecision.ClaimDecision(e.getKey(), e.getValue()[0], e.getValue()[1]))
                        .toList()));
    }

    private void signal(UUID caseId, ReviewDecision decision) {
        UUID taskId = (UUID) org.query("select id from tasks where case_id = ? and assignee_node_id = ?", caseId,
                org.id("backend_bot")).getFirst().get("id");
        temporal.getWorkflowClient().newWorkflowStub(TaskWorkflow.class, WorkflowIds.forTask(taskId)).decide(decision);
    }

    /** {@code user}'s GitHub token's reference in this test; the secret is set. */
    private String tokenOf(String user) {
        String name = "ORGASK_TOOL_" + user.toUpperCase(java.util.Locale.ROOT) + "_GITHUB_"
                + org.tenant().value().toString().replace("-", "").toUpperCase(java.util.Locale.ROOT);
        secrets.put(name, "github_pat_" + user);
        return "env:" + name;
    }

    /** zoe holds backend_bot; GitHub is registered, {@code owner}'s credential points at {@code secretRef}. */
    private void givenGitHubGrantedBy(String owner, String grantor, String secretRef) {
        org.run(jdbc -> jdbc.sql("""
                        insert into node_assignments (id, tenant_id, node_id, user_id, kind, starts_at)
                        values (?, ?, ?, ?, 'holder', now() - interval '1 day')""")
                .params(Uuid7.generate(), org.tenant().value(), org.id("backend_bot"), org.id("zoe")).update());
        givenGitHubOn("backend_bot", owner, grantor, secretRef);
    }

    /** GitHub is registered and granted on {@code node} by {@code grantor}; {@code owner}'s credential is set. */
    private void givenGitHubOn(String node, String owner, String grantor, String secretRef) {
        org.run(jdbc -> {
            jdbc.sql("""
                            insert into mcp_servers (id, tenant_id, name, transport, endpoint, auth_kind, config)
                            values (?, ?, 'GitHub', 'streamable_http', 'https://mcp.github.test/mcp/', 'user_token',
                                    '{"headers": {"X-MCP-Readonly": "true"}}')""")
                    .params(org.id("github"), org.tenant().value()).update();
            jdbc.sql("insert into user_credentials (tenant_id, user_id, mcp_server_id, secret_ref) values (?, ?, ?, ?)")
                    .params(org.tenant().value(), org.id(owner), org.id("github"), secretRef).update();
            jdbc.sql("""
                            insert into node_tools (tenant_id, node_id, mcp_server_id, allowed_tools, allowed_scopes,
                                                    label, granted_by)
                            values (?, ?, ?, '{list_issues,search_code}',
                                    '[{"owner": "acme", "repo": "payments-api"}]', 'confidential', ?)""")
                    .params(org.tenant().value(), org.id(node), org.id("github"), org.id(grantor)).update();
        });
    }

    private void assertAnsweredFromTheCharterOnly() {
        UUID caseId = cases.ask(org.tenant(), org.user("priya"), org.id("vp_eng"), "Release blockers?",
                CaseLimits.defaults());
        answer("carol", "None on frontend.");

        assertThat(result(caseId).kind()).isEqualTo("answer");
        assertThat(tools.sessionsOpened()).isZero();
        assertThat(model.conversations()).isEmpty();
        assertThat(org.query("select count(*) as n from tool_calls tc join tasks t on t.id = tc.task_id where t.case_id = ?",
                caseId).getFirst().get("n")).isEqualTo(0L);
        assertThat(model.requests()).extracting(request -> request.output().name()).contains("agent_answer");
    }

    // ------------------------------------------------------------------ LLM aggregation (ADR-0021)

    @Test
    void withoutARouterModelAggregationStaysRuleBased() {
        UUID caseId = cases.ask(org.tenant(), org.user("priya"), org.id("vp_eng"), "Release blockers?",
                CaseLimits.defaults());
        answer("carol", "None on frontend.");

        assertThat(result(caseId).kind()).isEqualTo("answer");
        assertThat(cases.view(org.tenant(), org.user("priya"), caseId).finalAnswer()).startsWith("Answers from 2 of 2 nodes:");
        assertThat(aggregationRequests()).isEmpty();
        assertThat(rootAggregation(caseId)).containsEntry("aggregator", "rules").containsEntry("fallback", null)
                .containsEntry("model", null);
    }

    @Test
    void aRouterModelMergesTheAnswersIntoCitedClaims() {
        useRouterModel("muse-ember-1.1");
        routing = request -> delegate(Map.of("frontend_lead", "Frontend blockers?", "backend_bot", "Backend blockers?"),
                "Both teams ship.");
        aggregation = request -> Map.of("claims", List.of(
                        Map.of("text", "Frontend has no blockers.", "sources", List.of(alias(request, "None on frontend."))),
                        Map.of("text", "Two engineers are on call.", "sources", List.of(alias(request, "2 engineers on call")))),
                "conflicts", List.of());

        UUID caseId = cases.ask(org.tenant(), org.user("priya"), org.id("vp_eng"), "Release blockers?",
                CaseLimits.defaults());
        answer("carol", "None on frontend.");

        assertThat(result(caseId).kind()).isEqualTo("answer");
        assertThat(cases.view(org.tenant(), org.user("priya"), caseId).finalAnswer()).isEqualTo("""
                - Frontend has no blockers. (frontend_lead)
                - Two engineers are on call. (backend_bot)""");
        assertThat(aggregationRequests()).singleElement()
                .satisfies(request -> assertThat(request.model()).isEqualTo("muse-ember-1.1"));
        assertThat(rootAggregation(caseId)).containsEntry("aggregator", "llm").containsEntry("fallback", null)
                .containsEntry("model", "muse-ember-1.1").containsEntry("input_tokens", 100)
                .containsEntry("produced_by", "system");
        // The agent's confidential HR claim stays confidential HR in the merged claim that cites it.
        assertThat(org.query("""
                select cl.label, cl.categories::text as categories, cardinality(cl.derived_from_claim_ids) as sources
                from cases c join claims cl on cl.response_id = c.final_response_id
                where c.id = ? and cl.text = 'Two engineers are on call.'""", caseId))
                .singleElement().satisfies(row -> {
                    assertThat(row.get("label")).isEqualTo("confidential");
                    assertThat(row.get("categories")).isEqualTo("{hr}");
                    assertThat(row.get("sources")).isEqualTo(1);
                });
    }

    @Test
    void anUnavailableAggregatorFallsBackToRulesAndTheCaseCompletes() {
        useRouterModel("muse-ember-1.1");
        routing = request -> delegate(Map.of("frontend_lead", "Frontend blockers?", "backend_bot", "Backend blockers?"),
                "Both teams ship.");
        aggregation = request -> {
            throw new LlmException(LlmException.Kind.TRANSIENT, "HTTP 503");
        };

        UUID caseId = cases.ask(org.tenant(), org.user("priya"), org.id("vp_eng"), "Release blockers?",
                CaseLimits.defaults());
        answer("carol", "None on frontend.");

        assertThat(result(caseId).kind()).isEqualTo("answer");
        assertThat(cases.view(org.tenant(), org.user("priya"), caseId).finalAnswer()).startsWith("Answers from 2 of 2 nodes:");
        assertThat(rootAggregation(caseId)).containsEntry("aggregator", "rules")
                .containsEntry("fallback", "LLM aggregator unavailable (transient)").containsEntry("model", null);
    }

    @Test
    void routingAndAggregationMayTakeLongerThanThirtySeconds() {
        UUID caseId = cases.ask(org.tenant(), org.user("priya"), org.id("vp_eng"), "Release blockers?",
                CaseLimits.defaults());
        answer("carol", "None on frontend.");
        result(caseId);
        UUID rootTask = (UUID) org.query("select id from tasks where case_id = ? and depth = 0", caseId)
                .getFirst().get("id");

        Map<String, Long> timeouts = new HashMap<>();
        temporal.getWorkflowClient().fetchHistory(WorkflowIds.forTask(rootTask)).getEvents().stream()
                .filter(event -> event.hasActivityTaskScheduledEventAttributes())
                .map(event -> event.getActivityTaskScheduledEventAttributes())
                .forEach(scheduled -> timeouts.put(scheduled.getActivityType().getName(),
                        scheduled.getStartToCloseTimeout().getSeconds()));

        // New cases aggregate through AggregateForReview (ADR-0022); Aggregate is only replayed by older ones.
        assertThat(timeouts).containsEntry("Route", 300L).containsEntry("AggregateForReview", 300L);
    }

    /** The audit details and response of the case's root aggregation. */
    // ------------------------------------------------------------------ holds (ADR-0022)

    @Test
    void aConflictAtAHumanNodeWaitsForItsHolderAndGoesUpOnceApproved() {
        UUID caseId = conflictAtVpEng(CaseLimits.defaults());
        UUID review = awaitReview(caseId, "priya");

        // AC1: held. A draft nobody above can read, the task waits, priya is asked, and the case is still open.
        assertThat(vpEng(caseId, "select state from tasks t where t.case_id = ? and t.assignee_node_id = ?"))
                .containsEntry("state", "awaiting_approval");
        assertThat(vpEng(caseId, """
                select h.state, h.triggered::text as triggered, cardinality(h.held_claim_ids) as held,
                       (h.conflicts -> 0 ->> 'confidence')::numeric::text as confidence, r.status as draft
                from holds h join responses r on r.id = h.draft_response_id
                join tasks t on t.id = h.task_id where t.case_id = ? and t.assignee_node_id = ?"""))
                .containsEntry("state", "awaiting_review").containsEntry("triggered", "{conflict}")
                .containsEntry("held", 3).containsEntry("confidence", "0.8").containsEntry("draft", "draft");
        await(() -> notices.stream().anyMatch(n -> n.requestId().equals(review) && n.review() && !n.reminder()),
                "priya asked to review");
        assertThat(cases.view(org.tenant(), org.user("maya"), caseId).status()).isEqualTo("open");

        // AC2: approved as is. The draft goes up unchanged, with priya as approver, and the case completes.
        humans.approve(org.tenant(), org.user("priya"), review);

        assertThat(result(caseId).kind()).isEqualTo("answer");
        assertThat(cases.view(org.tenant(), org.user("maya"), caseId).finalAnswer())
                .contains("Frontend says on track; backend reports two blockers.");
        assertThat(vpEng(caseId, """
                select r.status, r.version, r.approved_by_user_id, h.state, h.decision, h.decided_by,
                       h.final_response_id = h.draft_response_id as draft_went_up
                from holds h join responses r on r.id = h.final_response_id
                join tasks t on t.id = h.task_id where t.case_id = ? and t.assignee_node_id = ?"""))
                .containsEntry("status", "submitted").containsEntry("version", 1)
                .containsEntry("approved_by_user_id", org.id("priya")).containsEntry("state", "resolved")
                .containsEntry("decision", "approve").containsEntry("decided_by", org.id("priya"))
                .containsEntry("draft_went_up", true);
    }

    @Test
    void aReviewerWhoWritesTheAnswerReplacesTheHeldClaims() {
        UUID caseId = conflictAtVpEng(CaseLimits.defaults());
        UUID review = awaitReview(caseId, "priya");

        humans.rewrite(org.tenant(), org.user("priya"), review, "Backend has two blockers; launch slips a week.");

        // AC3: a second version goes up, the draft is superseded, and the held claims don't reach the asker.
        assertThat(result(caseId).kind()).isEqualTo("answer");
        assertThat(cases.view(org.tenant(), org.user("maya"), caseId).finalAnswer())
                .contains("Backend has two blockers; launch slips a week. (reviewed at vp_eng)")
                .doesNotContain("The web app is on track.");
        assertThat(org.query("""
                select r.version, r.status, r.approved_by_user_id from responses r join tasks t on t.id = r.task_id
                where t.case_id = ? and t.assignee_node_id = ? order by r.version""", caseId, org.id("vp_eng")))
                .extracting(row -> row.get("version"), row -> row.get("status"), row -> row.get("approved_by_user_id"))
                .containsExactly(tuple(1, "superseded", null), tuple(2, "submitted", org.id("priya")));
        assertThat(vpEng(caseId, """
                select cl.label, cardinality(cl.derived_from_claim_ids) as sources
                from responses r join claims cl on cl.response_id = r.id join tasks t on t.id = r.task_id
                where t.case_id = ? and t.assignee_node_id = ? and r.status = 'submitted'"""))
                .containsEntry("label", "confidential").containsEntry("sources", 2);
    }

    @Test
    void aConflictAtANodeTheAskerHoldsIsNotHeldForTheAsker() {   // #28
        // maya holds vp_eng too (a small org): her own question must not wait for her own review there.
        org.run(jdbc -> {
            jdbc.sql("update node_assignments set ends_at = now() where node_id = ?").param(org.id("vp_eng")).update();
            jdbc.sql("""
                            insert into node_assignments (id, tenant_id, node_id, user_id, kind, starts_at)
                            values (?, ?, ?, ?, 'holder', now())""")
                    .params(Uuid7.generate(), org.tenant().value(), org.id("vp_eng"), org.id("maya")).update();
        });
        UUID caseId = conflictAtVpEng(new CaseLimits(4, 8, Duration.ofDays(1).toMillis(), HOUR.toMillis()));

        assertThat(result(caseId).kind()).isEqualTo("answer");
        assertThat(org.query("select h.id from holds h join tasks t on t.id = h.task_id where t.case_id = ?", caseId))
                .as("no hold anywhere").isEmpty();
        assertThat(cases.view(org.tenant(), org.user("maya"), caseId).finalAnswer()).contains("Conflicting answers");
    }

    @Test
    void aNodeHandedToTheAskerAfterRoutingDoesNotHoldForThem() {   // #28, review finding
        scriptConflict();
        UUID caseId = cases.ask(org.tenant(), org.user("maya"), org.id("ceo"), "Is the launch on track?",
                new CaseLimits(4, 8, Duration.ofDays(1).toMillis(), HOUR.toMillis()));
        awaitInbox("carol");   // vp_eng has routed, with priya holding it: its hold policy is taken
        org.run(jdbc -> {
            jdbc.sql("update node_assignments set ends_at = now() where node_id = ?").param(org.id("vp_eng")).update();
            jdbc.sql("""
                            insert into node_assignments (id, tenant_id, node_id, user_id, kind, starts_at)
                            values (?, ?, ?, ?, 'holder', now())""")
                    .params(Uuid7.generate(), org.tenant().value(), org.id("vp_eng"), org.id("maya")).update();
        });
        answer("carol", "The web app is on track.");

        assertThat(result(caseId).kind()).isEqualTo("answer");
        assertThat(org.query("select h.id from holds h join tasks t on t.id = h.task_id where t.case_id = ?", caseId))
                .as("maya holds vp_eng now: her question doesn't wait for her").isEmpty();
    }

    @Test
    void aHoldNobodyDecidesIsRemindedEscalatedAndReleasedMarkedWhenTheWindowEnds() {
        UUID caseId = conflictAtVpEngAskedBySam(new CaseLimits(4, 8, Duration.ofDays(1).toMillis(), HOUR.toMillis()));
        UUID review = awaitReview(caseId, "priya");

        // AC11: the SLA passes: priya is reminded, then the manager above (maya) is asked.
        temporal.sleep(HOUR.plusMinutes(1));
        await(() -> notices.stream().anyMatch(n -> n.requestId().equals(review) && n.reminder()), "reminder sent");
        assertThat(vpEng(caseId, "select h.state from holds h join tasks t on t.id = h.task_id "
                + "where t.case_id = ? and t.assignee_node_id = ?"))
                .as("a reminder isn't an escalation (#14)").containsEntry("state", "awaiting_review");
        temporal.sleep(HOUR.plusMinutes(1));
        UUID escalated = awaitReview(caseId, "maya");
        assertThat(vpEng(caseId, "select h.state from holds h join tasks t on t.id = h.task_id "
                + "where t.case_id = ? and t.assignee_node_id = ?")).containsEntry("state", "escalated");

        // AC4: nobody decides. When the window ends the answer goes up unchanged, marked as not reviewed.
        assertThat(result(caseId).kind()).isEqualTo("answer");
        assertThat(cases.view(org.tenant(), org.user("maya"), caseId).finalAnswer())
                .contains("Frontend says on track; backend reports two blockers.")
                .contains("Not reviewed: vp_eng held this answer for review, but nobody decided before the deadline.");
        assertThat(vpEng(caseId, "select h.state, h.decision from holds h join tasks t on t.id = h.task_id "
                + "where t.case_id = ? and t.assignee_node_id = ?"))
                .containsEntry("state", "released").containsEntry("decision", null);

        assertThat(closedRequests).as("both review DMs lose their buttons at the deadline (#17)").contains(
                new RequestClosed(org.tenant().value(), review, RequestClosed.Reason.EXPIRED),
                new RequestClosed(org.tenant().value(), escalated, RequestClosed.Reason.EXPIRED));

        // AC9: a decision after the release is refused, and what went up doesn't change.
        assertThatThrownBy(() -> humans.approve(org.tenant(), org.user("maya"), escalated))
                .isInstanceOf(ConflictException.class);
        assertThatThrownBy(() -> humans.rewrite(org.tenant(), org.user("priya"), review, "Too late."))
                .isInstanceOf(ConflictException.class);
    }

    @Test
    void theManagerAHoldEscalatedToCanDecide() {
        UUID caseId = conflictAtVpEngAskedBySam(new CaseLimits(4, 8, Duration.ofDays(1).toMillis(), HOUR.toMillis()));
        awaitReview(caseId, "priya");
        temporal.sleep(HOUR.plusMinutes(1));
        temporal.sleep(HOUR.plusMinutes(1));

        humans.approve(org.tenant(), org.user("maya"), awaitReview(caseId, "maya"));

        assertThat(result(caseId).kind()).isEqualTo("answer");
        assertThat(vpEng(caseId, "select h.state, h.decided_by from holds h join tasks t on t.id = h.task_id "
                + "where t.case_id = ? and t.assignee_node_id = ?"))
                .containsEntry("state", "resolved").containsEntry("decided_by", org.id("maya"));
    }

    @Test
    void theReviewerSeesTheHeldClaimsAndHowSureTheModelIsThatTheyConflict() {
        UUID caseId = conflictAtVpEng(CaseLimits.defaults());
        UUID review = awaitReview(caseId, "priya");

        assertThat(humans.inbox(org.tenant(), org.user("priya"))).singleElement().satisfies(entry -> {
            assertThat(entry.requestId()).isEqualTo(review);
            assertThat(entry.kind()).isEqualTo("review");
            assertThat(entry.nodeTitle()).isEqualTo("vp_eng");
        });

        // AC1: the question, every held claim with where it comes from, and the confidence on the conflict.
        ReviewView view = humans.review(org.tenant(), org.user("priya"), review);
        assertThat(view.caseId()).isEqualTo(caseId);
        assertThat(view.question()).isEqualTo("Is engineering ready?");
        assertThat(view.windowEndsAt()).isNotNull();
        assertThat(view.unseenClaims()).isZero();
        assertThat(view.claims())
                .extracting(ReviewView.Claim::text, ReviewView.Claim::held, ReviewView.Claim::confidence)
                .containsExactly(
                        tuple("The web app is on track.", true, null),
                        tuple("Backend has two blockers.", true, null),
                        tuple("Frontend says on track; backend reports two blockers.", true, 0.8));
        assertThat(view.claims().get(1).label()).isEqualTo("confidential");
        assertThat(view.claims().get(1).sources()).containsExactly("backend_bot");

        // Nobody else sees it, not even someone who could guess the id.
        assertThatThrownBy(() -> humans.review(org.tenant(), org.user("sam"), review))
                .isInstanceOf(NotFoundException.class);
        assertThatThrownBy(() -> humans.review(org.tenant(), org.user("maya"), review))
                .isInstanceOf(NotFoundException.class);
    }

    @Test
    void aReviewerSeesOnlyTheClaimsWhoseAnswersTheyMayViewAndTheRestGoUpUnreviewed() {
        UUID caseId = conflictAtVpEng(CaseLimits.defaults());
        UUID review = awaitReview(caseId, "priya");
        // A reorg while the answer is held: frontend_lead now reports to vp_sales, so priya can't view carol's answer.
        move("frontend_lead", "vp_sales");

        // AC10: carol's claim and the conflict that cites it are not shown, only counted.
        ReviewView view = humans.review(org.tenant(), org.user("priya"), review);
        assertThat(view.claims()).extracting(ReviewView.Claim::text).containsExactly("Backend has two blockers.");
        assertThat(view.unseenClaims()).isEqualTo(2);

        humans.rewrite(org.tenant(), org.user("priya"), review, "Backend needs another week.");

        // priya's statement replaces only what she saw; the rest goes up as it was, with a note saying so.
        assertThat(result(caseId).kind()).isEqualTo("answer");
        assertThat(cases.view(org.tenant(), org.user("maya"), caseId).finalAnswer())
                .contains("Backend needs another week. (reviewed at vp_eng)")
                .contains("The web app is on track.")
                .contains("2 statements went up unreviewed: the reviewer at vp_eng can't see where they come from.");
        assertThat(vpEng(caseId, """
                select cardinality(cl.derived_from_claim_ids) as sources, cl.label
                from responses r join claims cl on cl.response_id = r.id join tasks t on t.id = r.task_id
                where t.case_id = ? and t.assignee_node_id = ? and r.status = 'submitted'
                  and cl.text = 'Backend needs another week.'"""))
                .containsEntry("sources", 1).containsEntry("label", "confidential");
    }

    @Test
    void approvingWhatTheReviewerSawSendsTheRestUpMarkedAsUnreviewed() {
        UUID caseId = conflictAtVpEng(CaseLimits.defaults());
        UUID review = awaitReview(caseId, "priya");
        move("frontend_lead", "vp_sales");

        humans.approve(org.tenant(), org.user("priya"), review);

        assertThat(result(caseId).kind()).isEqualTo("answer");
        assertThat(cases.view(org.tenant(), org.user("maya"), caseId).finalAnswer())
                .contains("Frontend says on track; backend reports two blockers.")
                .contains("2 statements went up unreviewed: the reviewer at vp_eng can't see where they come from.");
        // Not the draft as it was: a second version with the note, which priya approved.
        assertThat(vpEng(caseId, """
                select r.version, r.approved_by_user_id, h.decision
                from holds h join responses r on r.id = h.final_response_id
                join tasks t on t.id = h.task_id where t.case_id = ? and t.assignee_node_id = ?"""))
                .containsEntry("version", 2).containsEntry("approved_by_user_id", org.id("priya"))
                .containsEntry("decision", "approve");
    }

    @Test
    void aReviewerWhoCanSeeNoneOfTheHeldClaimsCanOnlyApprove() {
        UUID caseId = conflictAtVpEng(CaseLimits.defaults());
        UUID review = awaitReview(caseId, "priya");
        move("frontend_lead", "vp_sales");
        move("backend_bot", "vp_sales");

        assertThat(humans.review(org.tenant(), org.user("priya"), review).claims()).isEmpty();
        assertThatThrownBy(() -> humans.rewrite(org.tenant(), org.user("priya"), review, "Guessing."))
                .isInstanceOf(ConflictException.class);

        humans.approve(org.tenant(), org.user("priya"), review);
        assertThat(result(caseId).kind()).isEqualTo("answer");
        assertThat(cases.view(org.tenant(), org.user("maya"), caseId).finalAnswer())
                .contains("3 statements went up unreviewed");
    }

    @Test
    void onlyTheReviewerCanDecideAndOnlyOnce() {
        UUID caseId = conflictAtVpEng(CaseLimits.defaults());
        UUID review = awaitReview(caseId, "priya");

        assertThatThrownBy(() -> humans.approve(org.tenant(), org.user("sam"), review))
                .isInstanceOf(NotFoundException.class);
        assertThatThrownBy(() -> humans.rewrite(org.tenant(), org.user("priya"), review, " "))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> humans.answer(org.tenant(), org.user("priya"), review, "An answer.", false))
                .as("a review is not a question").isInstanceOf(ConflictException.class);

        humans.approve(org.tenant(), org.user("priya"), review);
        result(caseId);
        assertThatThrownBy(() -> humans.approve(org.tenant(), org.user("priya"), review))
                .isInstanceOf(ConflictException.class);
    }

    @Test
    void aConflictAtTheOriginIsNotHeldTheAskerSeesIt() {
        scriptConflict();
        UUID caseId = cases.ask(org.tenant(), org.user("priya"), org.id("vp_eng"), "Is engineering ready?",
                CaseLimits.defaults());
        answer("carol", "The web app is on track.");

        // AC6: the origin never holds; the conflict is marked in the answer as before.
        assertThat(result(caseId).kind()).isEqualTo("answer");
        assertThat(cases.view(org.tenant(), org.user("priya"), caseId).finalAnswer())
                .contains("Conflicting answers:").contains("Frontend says on track; backend reports two blockers.");
        assertThat(org.query("select h.id from holds h join tasks t on t.id = h.task_id where t.case_id = ?", caseId))
                .isEmpty();
    }

    @Test
    void anAnswerWithoutConflictsGoesUpAtOnce() {
        scriptConflict();
        aggregation = request -> request.input().contains("<question>Is engineering ready?</question>")
                ? Map.of("claims", List.of(
                        Map.of("text", "The web app is on track.",
                                "sources", List.of(alias(request, "The web app is on track."))),
                        Map.of("text", "Backend has two blockers.",
                                "sources", List.of(alias(request, "Backend has two blockers.")))),
                        "conflicts", List.of())
                : Map.of("claims", List.of(), "conflicts", List.of());
        UUID caseId = cases.ask(org.tenant(), org.user("maya"), org.id("ceo"), "Is the launch on track?",
                CaseLimits.defaults());
        answer("carol", "The web app is on track.");

        // AC5 (and AC7: rule-based aggregation reports no conflicts, so the other tests here never hold either).
        assertThat(result(caseId).kind()).isEqualTo("answer");
        assertThat(org.query("select h.id from holds h join tasks t on t.id = h.task_id where t.case_id = ?", caseId))
                .isEmpty();
    }

    /**
     * maya asks at ceo; ceo asks vp_eng, which asks frontend_lead (carol answers) and backend_bot (the agent). Their
     * answers contradict each other, and the model reports the conflict at vp_eng with confidence 0.8.
     */
    @Test
    void aConflictBetweenTwoNodesInsideOneManagersAnswerIsKept() {   // #27, review finding
        useRouterModel("muse-ember-1.1");
        routing = request -> offers(request, "vp_sales")
                ? delegate(Map.of("vp_eng", "Is engineering ready?", "vp_sales", "Is sales ready?"), "Both sides.")
                : delegate(Map.of("frontend_lead", "Is the web app ready?", "backend_bot", "Is the backend ready?"),
                        "Both teams ship.");
        agent = request -> Map.of("answered", true, "answer", "Backend has two blockers.", "confidence", 0.8,
                "declineReason", "", "claims", List.of(Map.of("text", "Backend has two blockers.", "label",
                        "internal", "categories", List.of())));
        // vp_eng's merge gets nothing usable, so carol's and backend_bot's claims go up in one answer (rules); ceo's
        // model sees them both under vp_eng and reports the conflict.
        aggregation = request -> request.input().contains("<question>Is the launch on track?</question>")
                ? Map.of("claims", List.of(
                        Map.of("text", "The web app is on track.",
                                "sources", List.of(alias(request, "The web app is on track."))),
                        Map.of("text", "Backend has two blockers.",
                                "sources", List.of(alias(request, "Backend has two blockers."))),
                        Map.of("text", "Sales is ready.", "sources", List.of(alias(request, "Sales is ready.")))),
                        "conflicts", List.of(Map.of("text", "Frontend says on track; backend reports two blockers.",
                                "sources", List.of(alias(request, "The web app is on track."),
                                        alias(request, "Backend has two blockers.")),
                                "confidence", 0.8)))
                : Map.of("claims", List.of(), "conflicts", List.of());

        UUID caseId = cases.ask(org.tenant(), org.user("maya"), org.id("ceo"), "Is the launch on track?",
                CaseLimits.defaults());
        answer("carol", "The web app is on track.");
        answer("sam", "Sales is ready.");

        assertThat(result(caseId).kind()).isEqualTo("answer");
        assertThat(cases.view(org.tenant(), org.user("maya"), caseId).finalAnswer())
                .as("frontend_lead and backend_bot are two nodes, though both reached ceo through vp_eng")
                .contains("Conflicting answers");
    }

    @Test
    void aClaimAsideIsStoredSoTheLevelAboveKnowsIt() {   // #29, review finding
        useRouterModel("muse-ember-1.1");
        routing = request -> offers(request, "vp_eng")
                ? delegate(Map.of("vp_eng", "Is engineering ready?"), "Engineering.")
                : delegate(Map.of("frontend_lead", "Is the web app ready?", "backend_bot", "Is the backend ready?"),
                        "Both teams ship.");
        agent = request -> Map.of("answered", true, "answer", "QA runs on Fridays.", "confidence", 0.8,
                "declineReason", "", "claims", List.of(Map.of("text", "QA runs on Fridays.", "label", "internal",
                        "categories", List.of())));
        aggregation = request -> {
            if (request.input().contains("<question>Is engineering ready?</question>")) {
                return Map.of("claims", List.of(
                        Map.of("text", "The web app is on track.", "answers_question", true,
                                "sources", List.of(alias(request, "The web app is on track."))),
                        Map.of("text", "QA runs on Fridays.", "answers_question", false,
                                "sources", List.of(alias(request, "QA runs on Fridays.")))),
                        "conflicts", List.of());
            }
            return Map.of("claims", List.of(), "conflicts", List.of());
        };

        UUID caseId = cases.ask(org.tenant(), org.user("maya"), org.id("ceo"), "Is the launch on track?",
                CaseLimits.defaults());
        answer("carol", "The web app is on track.");
        result(caseId);

        assertThat(org.query("""
                        select c.text, c.answers_question from claims c join responses r on r.id = c.response_id
                        join tasks t on t.id = r.task_id where t.case_id = ? and t.assignee_node_id = ?
                        order by c.ordinal""", caseId, org.id("vp_eng")))
                .extracting(row -> row.get("text"), row -> row.get("answers_question"))
                .containsExactly(tuple("The web app is on track.", true), tuple("QA runs on Fridays.", false));
        assertThat(cases.view(org.tenant(), org.user("maya"), caseId).finalAnswer())
                .containsSubsequence("The web app is on track.", "Also said (1):", "QA runs on Fridays.");
    }

    private UUID conflictAtVpEng(CaseLimits limits) {
        scriptConflict();
        UUID caseId = cases.ask(org.tenant(), org.user("maya"), org.id("ceo"), "Is the launch on track?", limits);
        answer("carol", "The web app is on track.");
        return caseId;
    }

    /** As {@link #conflictAtVpEng}, asked by sam (consulting the ceo node), so maya above vp_eng isn't the asker (#22). */
    private UUID conflictAtVpEngAskedBySam(CaseLimits limits) {
        consultableBySales("ceo");
        scriptConflict();
        UUID caseId = cases.ask(org.tenant(), org.user("sam"), org.id("ceo"), "Is the launch on track?", limits);
        answer("carol", "The web app is on track.");
        return caseId;
    }

    /** Lets sam, who holds vp_sales, ask at {@code node} (a consult link, I3). */
    private void consultableBySales(String node) {
        org.run(jdbc -> jdbc.sql("""
                        insert into consult_links (tenant_id, graph_id, target_node_id, source_node_id)
                        values (?, ?, ?, ?)""")
                .params(org.tenant().value(), org.id("acme_org"), org.id(node), org.id("vp_sales")).update());
        syncAuthz();
    }

    private void scriptConflict() {
        useRouterModel("muse-ember-1.1");
        routing = request -> offers(request, "vp_eng")
                ? delegate(Map.of("vp_eng", "Is engineering ready?"), "Launch readiness is engineering.")
                : delegate(Map.of("frontend_lead", "Is the web app ready?", "backend_bot", "Is the backend ready?"),
                        "Both teams ship.");
        agent = request -> Map.of("answered", true, "answer", "Backend has two blockers.", "confidence", 0.8,
                "declineReason", "", "claims", List.of(Map.of("text", "Backend has two blockers.", "label",
                        "confidential", "categories", List.of())));
        // vp_eng's aggregation reports the conflict; ceo's gets nothing usable and falls back to rules.
        aggregation = request -> request.input().contains("<question>Is engineering ready?</question>")
                ? Map.of("claims", List.of(
                        Map.of("text", "The web app is on track.",
                                "sources", List.of(alias(request, "The web app is on track."))),
                        Map.of("text", "Backend has two blockers.",
                                "sources", List.of(alias(request, "Backend has two blockers.")))),
                        "conflicts", List.of(Map.of("text", "Frontend says on track; backend reports two blockers.",
                                "sources", List.of(alias(request, "The web app is on track."),
                                        alias(request, "Backend has two blockers.")),
                                "confidence", 0.8)))
                : Map.of("claims", List.of(), "conflicts", List.of());
    }

    /**
     * The open review request {@code person} has for the case, once there is one. By then the relay has told SpiceDB
     * about the children's responses, as the app's relay scheduler does long before a person opens a review.
     */
    private UUID awaitReview(UUID caseId, String person) {
        String sql = """
                select h.id from hitl_requests h join tasks t on t.id = h.task_id
                where t.case_id = ? and h.recipient_user_id = ? and h.kind = 'review' and h.status = 'pending'""";
        await(() -> !org.query(sql, caseId, org.id(person)).isEmpty(), person + "'s review request");
        syncAuthz();
        return (UUID) org.query(sql, caseId, org.id(person)).getFirst().get("id");
    }

    /** Applies every pending Postgres change to SpiceDB (the app runs the relay on a schedule). */
    private void syncAuthz() {
        while (relay.processPending(org.tenant(), 1000).outboxRows() > 0) {
            // drain
        }
    }

    /** A reorg: {@code node} now reports to {@code parent}, and SpiceDB knows it. */
    private void move(String node, String parent) {
        org.run(jdbc -> jdbc.sql("update nodes set parent_id = ? where id = ?").params(org.id(parent), org.id(node))
                .update());
        syncAuthz();
    }

    /** One row about vp_eng's task: the query takes the case id and the node id. */
    private Map<String, Object> vpEng(UUID caseId, String sql) {
        return org.query(sql, caseId, org.id("vp_eng")).getFirst();
    }

    // ------------------------------------------------------------------ setting hold policies (AC12)

    private static final HoldPolicySettings ONE_HOUR_WITHHELD =
            new HoldPolicySettings(List.of("conflict"), "withhold_held", HOUR);

    @Test
    void aNodesHolderAndTheManagersAboveItSetItsHoldPolicy() {
        assertThat(policies.nodePolicy(org.tenant(), org.user("priya"), org.id("vp_eng")))
                .extracting(HoldPolicyView::source, HoldPolicyView::holdWhen, HoldPolicyView::onTimeout,
                        HoldPolicyView::reserve)
                .containsExactly("built_in", List.of("conflict"), null, "PT4H");

        HoldPolicyView set = policies.setNodePolicy(org.tenant(), org.user("priya"), org.id("vp_eng"), ONE_HOUR_WITHHELD);

        assertThat(set).extracting(HoldPolicyView::source, HoldPolicyView::onTimeout, HoldPolicyView::reserve,
                HoldPolicyView::updatedBy).containsExactly("node", "withhold_held", "PT1H", org.id("priya"));
        assertThat(org.query("""
                select actor_user_id, action, object_type from audit_events where object_id = ?""", org.id("vp_eng")))
                .extracting(row -> row.get("actor_user_id"), row -> row.get("action"), row -> row.get("object_type"))
                .containsExactly(tuple(org.id("priya"), "hold_policy.updated", "node"));
        // The manager above may change it too.
        assertThat(policies.setNodePolicy(org.tenant(), org.user("maya"), org.id("vp_eng"),
                new HoldPolicySettings(List.of("conflict"), null, HOUR)).updatedBy()).isEqualTo(org.id("maya"));

        // The next case keeps back the hour it now says.
        UUID caseId = cases.ask(org.tenant(), org.user("maya"), org.id("ceo"), "Is the launch on track?",
                CaseLimits.defaults());
        assertThat(deadline(caseId, "frontend_lead")).isEqualTo(deadline(caseId, "ceo") - 2 * MINUTE_MS - HOUR.toMillis());
    }

    @Test
    void nobodyElseSeesOrSetsANodesHoldPolicy() {
        for (String person : List.of("carol", "sam", "zoe")) {   // a report, a peer, someone with no node
            assertThatThrownBy(() -> policies.nodePolicy(org.tenant(), org.user(person), org.id("vp_eng")))
                    .as(person).isInstanceOf(NotFoundException.class);
            assertThatThrownBy(() -> policies.setNodePolicy(org.tenant(), org.user(person), org.id("vp_eng"),
                    ONE_HOUR_WITHHELD)).as(person).isInstanceOf(NotFoundException.class);
            assertThatThrownBy(() -> policies.clearNodePolicy(org.tenant(), org.user(person), org.id("vp_eng")))
                    .as(person).isInstanceOf(NotFoundException.class);
        }
        assertThat(org.query("select id from hold_policies")).isEmpty();
    }

    @Test
    void onlyATenantAdminSetsTheTenantDefaultAndANodeFollowsItUntilItHasItsOwn() {
        assertThatThrownBy(() -> policies.setTenantDefault(org.tenant(), org.user("maya"), ONE_HOUR_WITHHELD))
                .isInstanceOf(NotFoundException.class);
        org.run(jdbc -> jdbc.sql("update users set is_admin = true where id = ?").param(org.id("zoe")).update());
        syncAuthz();

        assertThat(policies.tenantDefault(org.tenant(), org.user("zoe")).source()).isEqualTo("built_in");
        assertThat(policies.setTenantDefault(org.tenant(), org.user("zoe"), ONE_HOUR_WITHHELD).source())
                .isEqualTo("tenant");
        assertThat(policies.nodePolicy(org.tenant(), org.user("priya"), org.id("vp_eng")))
                .extracting(HoldPolicyView::source, HoldPolicyView::reserve).containsExactly("tenant", "PT1H");
        // An admin decides the default, not a node's own policy: that's authority over people's answers.
        assertThatThrownBy(() -> policies.setNodePolicy(org.tenant(), org.user("zoe"), org.id("vp_eng"),
                ONE_HOUR_WITHHELD)).isInstanceOf(NotFoundException.class);

        policies.setNodePolicy(org.tenant(), org.user("priya"), org.id("vp_eng"),
                new HoldPolicySettings(List.of(), null, null));
        assertThat(policies.nodePolicy(org.tenant(), org.user("priya"), org.id("vp_eng")))
                .extracting(HoldPolicyView::source, HoldPolicyView::holdWhen, HoldPolicyView::reserve)
                .containsExactly("node", List.of(), "PT4H");
        assertThat(policies.clearNodePolicy(org.tenant(), org.user("priya"), org.id("vp_eng")).source())
                .isEqualTo("tenant");
        assertThat(policies.clearTenantDefault(org.tenant(), org.user("zoe")).source()).isEqualTo("built_in");
    }

    @Test
    void aHoldPolicyIsCheckedBeforeItIsStored() {
        for (HoldPolicySettings invalid : List.of(
                new HoldPolicySettings(null, null, HOUR),                                  // say when, even never
                new HoldPolicySettings(List.of("always"), null, HOUR),                     // not built yet
                new HoldPolicySettings(List.of("conflict"), "release", HOUR),              // no such action
                new HoldPolicySettings(List.of("conflict"), null, Duration.ofSeconds(30)), // too short
                new HoldPolicySettings(List.of("conflict"), null, Duration.ofDays(31)))) { // too long
            assertThatThrownBy(() -> policies.setNodePolicy(org.tenant(), org.user("priya"), org.id("vp_eng"), invalid))
                    .as(invalid.toString()).isInstanceOf(IllegalArgumentException.class);
        }
        assertThat(org.query("select id from hold_policies")).isEmpty();
    }

    // ------------------------------------------------------------------ tenant default case timeout (AC14)

    @Test
    void aCaseAskedWithoutATimeoutRunsForTheTenantsDefault() {
        assertThat(cases.defaultLimits(org.tenant())).isEqualTo(CaseLimits.defaults());
        assertThatThrownBy(() -> settings.setDefaultCaseTimeout(org.tenant(), org.user("maya"), Duration.ofDays(7)))
                .isInstanceOf(NotFoundException.class);   // only a tenant admin
        org.run(jdbc -> jdbc.sql("update users set is_admin = true where id = ?").param(org.id("zoe")).update());
        syncAuthz();
        assertThat(settings.defaultCaseTimeout(org.tenant(), org.user("zoe")))
                .isEqualTo(new CaseTimeoutView("PT72H", "built_in"));

        assertThat(settings.setDefaultCaseTimeout(org.tenant(), org.user("zoe"), Duration.ofDays(7)))
                .isEqualTo(new CaseTimeoutView("PT168H", "tenant"));

        CaseLimits limits = cases.defaultLimits(org.tenant());
        assertThat(limits.timeoutMillis()).isEqualTo(Duration.ofDays(7).toMillis());
        assertThat(limits.humanSlaMillis()).isEqualTo(CaseLimits.defaults().humanSlaMillis());
        UUID caseId = cases.ask(org.tenant(), org.user("maya"), org.id("ceo"), "Is the launch on track?", limits);
        assertThat(org.query("select (limits ->> 'timeout_ms')::bigint as timeout from cases where id = ?", caseId))
                .singleElement().isEqualTo(Map.of("timeout", Duration.ofDays(7).toMillis()));
        assertThat(org.query("select action, actor_user_id from audit_events where object_id = ?", org.tenant().value()))
                .extracting(row -> row.get("action"), row -> row.get("actor_user_id"))
                .containsExactly(tuple("tenant_settings.updated", org.id("zoe")));
    }

    @Test
    void aShortDefaultTimeoutShortensTheHumanSlaToo() {
        org.run(jdbc -> jdbc.sql("update users set is_admin = true where id = ?").param(org.id("zoe")).update());
        syncAuthz();
        settings.setDefaultCaseTimeout(org.tenant(), org.user("zoe"), HOUR);

        assertThat(cases.defaultLimits(org.tenant()).humanSlaMillis()).isEqualTo(HOUR.toMillis());
        // Slack's "Answer within" picks the timeout, whatever the default; the SLA follows the same rule.
        assertThat(cases.defaultLimits(org.tenant(), Duration.ofDays(7)))
                .isEqualTo(new CaseLimits(4, 8, Duration.ofDays(7).toMillis(), 4 * HOUR.toMillis()));
        assertThat(cases.defaultLimits(org.tenant(), HOUR).humanSlaMillis()).isEqualTo(HOUR.toMillis());

        assertThat(settings.clearDefaultCaseTimeout(org.tenant(), org.user("zoe")).source()).isEqualTo("built_in");
        assertThat(cases.defaultLimits(org.tenant())).isEqualTo(CaseLimits.defaults());
    }

    @Test
    void aDefaultTimeoutIsBetweenAMinuteAndThirtyDays() {
        org.run(jdbc -> jdbc.sql("update users set is_admin = true where id = ?").param(org.id("zoe")).update());
        syncAuthz();
        for (Duration invalid : java.util.Arrays.asList(null, Duration.ofSeconds(30), Duration.ofDays(31))) {
            assertThatThrownBy(() -> settings.setDefaultCaseTimeout(org.tenant(), org.user("zoe"), invalid))
                    .as(String.valueOf(invalid)).isInstanceOf(IllegalArgumentException.class);
        }
    }

    // ------------------------------------------------------------------ hold policies (ADR-0022 §4)

    @Test
    void aHumanNodeThatMayHoldGivesItsChildrenLessTimeAndKeepsThePolicyItUsed() {
        UUID caseId = cases.ask(org.tenant(), org.user("maya"), org.id("ceo"), "Is the launch on track?",
                CaseLimits.defaults());
        long ceo = deadline(caseId, "ceo");

        // The origin never holds: its children lose only the aggregation margin, and it keeps no policy.
        assertThat(deadline(caseId, "vp_eng")).isEqualTo(ceo - MINUTE_MS);
        assertThat(deadline(caseId, "vp_sales")).isEqualTo(ceo - MINUTE_MS);
        assertThat(holdPolicy(caseId, "ceo")).isNull();

        // vp_eng is held by priya and below the origin: the default policy keeps 4 hours back from its children.
        assertThat(deadline(caseId, "frontend_lead")).isEqualTo(ceo - 2 * MINUTE_MS - 4 * HOUR.toMillis());
        assertThat(deadline(caseId, "backend_bot")).isEqualTo(ceo - 2 * MINUTE_MS - 4 * HOUR.toMillis());
        assertThat(holdPolicy(caseId, "vp_eng")).containsExactly(
                entry("hold_when", "[\"conflict\"]"), entry("on_timeout", null),
                entry("reserve_ms", 4 * HOUR.toMillis()), entry("reserved_ms", 4 * HOUR.toMillis()));

        answer("carol", "Frontend is on track for Friday.");
        answer("sam", "Two launch customers are waiting.");
        assertThat(result(caseId).kind()).isEqualTo("answer");
    }

    @Test
    void inAShortCaseANodeKeepsAtMostAQuarterOfItsRemainingTime() {
        UUID caseId = cases.ask(org.tenant(), org.user("maya"), org.id("ceo"), "Is the launch on track?",
                new CaseLimits(4, 8, HOUR.toMillis(), HOUR.toMillis() / 2));
        long vpEng = deadline(caseId, "vp_eng");
        long frontend = deadline(caseId, "frontend_lead");

        long reserved = (Long) holdPolicy(caseId, "vp_eng").get("reserved_ms");
        long quarterOfVpEngTime = (HOUR.toMillis() - MINUTE_MS) / 4;   // the ceo kept its 1-minute margin
        assertThat(reserved).isBetween(quarterOfVpEngTime - 10_000, quarterOfVpEngTime);
        assertThat(frontend).isEqualTo(vpEng - MINUTE_MS - reserved);
    }

    @Test
    void aNodesOwnPolicyWinsOverTheTenantDefault() {
        org.run(jdbc -> jdbc.sql("""
                        insert into hold_policies (id, tenant_id, node_id, reserve, updated_by)
                        values (?, ?, null, interval '2 hours', ?)""")
                .params(Uuid7.generate(), org.tenant().value(), org.id("maya")).update());
        UUID first = cases.ask(org.tenant(), org.user("maya"), org.id("ceo"), "Is the launch on track?",
                CaseLimits.defaults());
        assertThat(deadline(first, "frontend_lead"))
                .isEqualTo(deadline(first, "ceo") - 2 * MINUTE_MS - 2 * HOUR.toMillis());

        // vp_eng never holds, so its children get all its time, and its own timeout choice is what it kept.
        org.run(jdbc -> jdbc.sql("""
                        insert into hold_policies (id, tenant_id, node_id, hold_when, on_timeout, updated_by)
                        values (?, ?, ?, '{}', 'withhold_all', ?)""")
                .params(Uuid7.generate(), org.tenant().value(), org.id("vp_eng"), org.id("maya")).update());
        UUID second = cases.ask(org.tenant(), org.user("maya"), org.id("ceo"), "Who is on call?",
                CaseLimits.defaults());
        assertThat(deadline(second, "frontend_lead")).isEqualTo(deadline(second, "ceo") - 2 * MINUTE_MS);
        assertThat(holdPolicy(second, "vp_eng")).containsExactly(
                entry("hold_when", "[]"), entry("on_timeout", "withhold_all"),
                entry("reserve_ms", 4 * HOUR.toMillis()), entry("reserved_ms", 0L));
    }

    /** The task's deadline in epoch millis, once routing has created it. */
    private long deadline(UUID caseId, String node) {
        await(() -> !taskRows(caseId, node).isEmpty(), node + "'s task");
        return (Long) taskRows(caseId, node).getFirst().get("deadline_ms");
    }

    /** The policy snapshot the node kept when it routed, or null when it can't hold. */
    private Map<String, Object> holdPolicy(UUID caseId, String node) {
        await(() -> taskRows(caseId, node).stream().anyMatch(row -> row.get("routed") != null), node + " routed");
        Map<String, Object> row = taskRows(caseId, node).getFirst();
        if (row.get("hold_when") == null) {
            return null;
        }
        Map<String, Object> policy = new LinkedHashMap<>();
        for (String key : new String[] {"hold_when", "on_timeout", "reserve_ms", "reserved_ms"}) {
            policy.put(key, row.get(key));
        }
        return policy;
    }

    private List<Map<String, Object>> taskRows(UUID caseId, String node) {
        return org.query("""
                select (extract(epoch from deadline) * 1000)::bigint as deadline_ms,
                       routing_decision ->> 'action' as routed,
                       (hold_policy -> 'hold_when')::text as hold_when, hold_policy ->> 'on_timeout' as on_timeout,
                       (hold_policy ->> 'reserve_ms')::bigint as reserve_ms,
                       (hold_policy ->> 'reserved_ms')::bigint as reserved_ms
                from tasks where case_id = ? and assignee_node_id = ?""", caseId, org.id(node));
    }

    private Map<String, Object> rootAggregation(UUID caseId) {
        return org.query("""
                select a.details ->> 'aggregator' as aggregator, a.details ->> 'fallback' as fallback, r.model,
                       (r.cost ->> 'input_tokens')::int as input_tokens, r.produced_by
                from cases c join responses r on r.id = c.final_response_id
                join audit_events a on a.object_id = r.id and a.action = 'response.submitted'
                where c.id = ?""", caseId).getFirst();
    }

    private List<LlmRequest> aggregationRequests() {
        return model.requests().stream().filter(request -> request.output().name().equals("aggregated_answer")).toList();
    }

    // ------------------------------------------------------------------ hybrid nodes (ADR-0023)

    /** What frontend_lead's agent drafts in the hybrid tests: one confidential HR claim. */
    private static Map<String, Object> checkoutDraft() {
        return Map.of("answered", true, "answer", "The checkout UI is done.", "confidence", 0.9, "declineReason", "",
                "claims", List.of(Map.of("text", "The checkout UI is done", "label", "confidential",
                        "categories", List.of("hr"))));
    }

    @Test
    void aHybridNodeAtL2DraftsFirstAndAsksItsHolderToApprove() {
        hybrid("frontend_lead", 2);
        agent = request -> request.input().contains("frontend_lead") ? checkoutDraft() : defaultAgentAnswer();

        UUID caseId = cases.ask(org.tenant(), org.user("priya"), org.id("vp_eng"), "Is checkout ready?",
                CaseLimits.defaults());
        HumanTaskView request = awaitInbox("carol");

        assertThat(request.kind()).isEqualTo("approve_draft");
        Map<String, Object> draft = draftOf(request.requestId());
        assertThat(draft).containsEntry("status", "draft").containsEntry("kind", "answer")
                .containsEntry("produced_by", "hybrid").containsEntry("answer", "The checkout UI is done.");
        assertThat(((Number) draft.get("autonomy_level")).intValue()).isEqualTo(2);
        assertThat(org.query("select label, categories::text as categories from claims where response_id = ?",
                draft.get("id"))).singleElement()
                .satisfies(claim -> assertThat(claim).containsEntry("label", "confidential")
                        .containsEntry("categories", "{hr}"));
        assertThat(taskState(caseId, "frontend_lead")).isEqualTo("awaiting_human");
        assertThat(cases.view(org.tenant(), org.user("priya"), caseId).status()).isEqualTo("open");
        await(() -> notices.stream().anyMatch(n -> n.requestId().equals(request.requestId())), "carol's notice");
    }

    @Test
    void aHybridNodeAtL1AttachesTheDraftToTheQuestionAsNotes() {
        hybrid("frontend_lead", 1);
        agent = request -> request.input().contains("frontend_lead") ? checkoutDraft() : defaultAgentAnswer();

        cases.ask(org.tenant(), org.user("priya"), org.id("vp_eng"), "Is checkout ready?", CaseLimits.defaults());
        HumanTaskView request = awaitInbox("carol");

        assertThat(request.kind()).isEqualTo("answer");
        assertThat(request.hasNotes()).isTrue();
        assertThat(humans.draft(org.tenant(), org.user("carol"), request.requestId()))
                .satisfies(view -> {
                    assertThat(view.kind()).isEqualTo("answer");
                    assertThat(view.text()).isEqualTo("The checkout UI is done.");
                });
        Map<String, Object> notes = draftOf(request.requestId());
        assertThat(notes).containsEntry("status", "draft").containsEntry("produced_by", "hybrid")
                .containsEntry("answer", "The checkout UI is done.");
        assertThat(((Number) notes.get("autonomy_level")).intValue()).isEqualTo(1);
    }

    @Test
    void whenTheAgentCannotDraftTheHolderGetsAPlainQuestionAndAnswersIt() {
        hybrid("frontend_lead", 2);
        agent = request -> request.input().contains("frontend_lead")
                ? Map.of("answered", false, "answer", "", "confidence", 0, "claims", List.of(),
                        "declineReason", "My charter says nothing about checkout.")
                : defaultAgentAnswer();

        UUID caseId = cases.ask(org.tenant(), org.user("priya"), org.id("vp_eng"), "Is checkout ready?",
                CaseLimits.defaults());
        HumanTaskView request = awaitInbox("carol");

        assertThat(request.kind()).isEqualTo("answer");
        assertThat(request.hasNotes()).isFalse();
        assertThat(request.agentCouldNotDraft()).isEqualTo("My charter says nothing about checkout.");
        assertThatThrownBy(() -> humans.draft(org.tenant(), org.user("carol"), request.requestId()))
                .isInstanceOf(NotFoundException.class);
        assertThat(org.query("select draft_response_id from hitl_requests where id = ?", request.requestId()))
                .singleElement().satisfies(row -> assertThat(row.get("draft_response_id")).isNull());
        // The agent's attempt is kept (cost, feedback), but never attached and never sent up.
        assertThat(org.query("""
                select r.kind, r.status, r.answer from responses r join tasks t on t.id = r.task_id
                where t.case_id = ? and t.assignee_node_id = ?""", caseId, org.id("frontend_lead")))
                .singleElement().satisfies(row -> assertThat(row).containsEntry("kind", "declined")
                        .containsEntry("status", "draft").containsEntry("answer", "My charter says nothing about checkout."));

        humans.answer(org.tenant(), org.user("carol"), request.requestId(), "Checkout is done.", false);
        assertThat(result(caseId).kind()).isEqualTo("answer");
        CaseView view = cases.view(org.tenant(), org.user("priya"), caseId);
        assertThat(view.finalAnswer()).contains("Checkout is done.");
        assertThat(view.tasks()).filteredOn(t -> t.nodeTitle().equals("frontend_lead")).singleElement()
                .satisfies(t -> assertThat(t.producedBy()).isEqualTo("human"));
    }

    @Test
    void aHybridNodeAtL0IsAskedLikeAHumanNodeAndItsAgentIsNotCalled() {
        hybrid("frontend_lead", 0);

        cases.ask(org.tenant(), org.user("priya"), org.id("vp_eng"), "Is checkout ready?", CaseLimits.defaults());
        HumanTaskView request = awaitInbox("carol");

        assertThat(request.kind()).isEqualTo("answer");
        assertThat(org.query("select draft_response_id from hitl_requests where id = ?", request.requestId()))
                .singleElement().satisfies(row -> assertThat(row.get("draft_response_id")).isNull());
        assertThat(model.requests()).filteredOn(r -> r.output().name().equals("agent_answer"))
                .noneMatch(r -> r.input().contains("frontend_lead"));
    }

    @Test
    void aHybridNodeAboveL2DraftsForApprovalUntilHigherLevelsAreBuilt() {
        hybrid("frontend_lead", 3);
        agent = request -> request.input().contains("frontend_lead") ? checkoutDraft() : defaultAgentAnswer();

        cases.ask(org.tenant(), org.user("priya"), org.id("vp_eng"), "Is checkout ready?", CaseLimits.defaults());

        assertThat(awaitInbox("carol").kind()).isEqualTo("approve_draft");
    }

    @Test
    void theHolderReadsTheDraftWithItsClaimsAndLabels() {
        UUID caseId = checkoutDraftedAt(2, CaseLimits.defaults());
        HumanTaskView request = awaitInbox("carol");
        assertThat(request.hasNotes()).isFalse();
        assertThat(request.agentCouldNotDraft()).isNull();

        DraftView view = humans.draft(org.tenant(), org.user("carol"), request.requestId());

        assertThat(view.requestId()).isEqualTo(request.requestId());
        assertThat(view.caseId()).isEqualTo(caseId);
        assertThat(view.kind()).isEqualTo("approve_draft");
        assertThat(view.nodeTitle()).isEqualTo("frontend_lead");
        assertThat(view.question()).isEqualTo("Is checkout ready?");
        assertThat(view.status()).isEqualTo("pending");
        assertThat(view.dueAt()).isNotNull();
        assertThat(view.text()).isEqualTo("The checkout UI is done.");
        assertThat(view.confidence()).isEqualTo(0.9);
        assertThat(view.claims()).extracting(DraftView.Claim::text, DraftView.Claim::label, DraftView.Claim::categories)
                .containsExactly(tuple("The checkout UI is done", "confidential", List.of("hr")));
    }

    @Test
    void theHolderApprovesTheDraftAndItGoesUpUnchanged() {
        UUID caseId = checkoutDraftedAt(2, CaseLimits.defaults());
        HumanTaskView request = awaitInbox("carol");
        Map<String, Object> draft = draftOf(request.requestId());

        humans.approve(org.tenant(), org.user("carol"), request.requestId());

        assertThat(result(caseId).kind()).isEqualTo("answer");
        // AC2: the draft itself is submitted, with carol as approver; nothing new is written.
        assertThat(frontendResponses(caseId)).singleElement().satisfies(r -> {
            assertThat(r).containsEntry("id", draft.get("id")).containsEntry("status", "submitted")
                    .containsEntry("produced_by", "hybrid").containsEntry("approved_by_user_id", org.id("carol"));
            assertThat(((Number) r.get("autonomy_level")).intValue()).isEqualTo(2);
        });
        assertThat(org.query("select label from claims where response_id = ?", draft.get("id")))
                .extracting(row -> row.get("label")).containsExactly("confidential");
        assertThat(cases.view(org.tenant(), org.user("priya"), caseId).finalAnswer()).contains("The checkout UI is done");
        assertThat(draftOutcome(caseId)).isEqualTo("approved");
        assertThat(org.query("select status from hitl_requests where id = ?", request.requestId()))
                .singleElement().satisfies(row -> assertThat(row).containsEntry("status", "completed"));
    }

    @Test
    void theHolderEditsTheDraftAndTheirAnswerKeepsTheDraftsLabels() {
        UUID caseId = checkoutDraftedAt(2, CaseLimits.defaults());
        HumanTaskView request = awaitInbox("carol");
        Map<String, Object> draft = draftOf(request.requestId());

        humans.answer(org.tenant(), org.user("carol"), request.requestId(), "Done, but we retest on Thursday.", false);

        assertThat(result(caseId).kind()).isEqualTo("answer");
        // AC3: a new version in carol's words; the draft stays, as the feedback record.
        assertThat(frontendResponses(caseId)).extracting(r -> r.get("status"), r -> r.get("produced_by"),
                        r -> r.get("approved_by_user_id"), r -> r.get("answer"))
                .containsExactly(tuple("draft", "hybrid", null, "The checkout UI is done."),
                        tuple("submitted", "hybrid", org.id("carol"), "Done, but we retest on Thursday."));
        UUID draftClaim = (UUID) org.query("select id from claims where response_id = ?", draft.get("id"))
                .getFirst().get("id");
        assertThat(org.query("""
                select c.label, c.categories::text as categories, c.derived_from_claim_ids::text as derived
                from claims c join responses r on r.id = c.response_id join tasks t on t.id = r.task_id
                where t.case_id = ? and t.assignee_node_id = ? and r.status = 'submitted'""",
                caseId, org.id("frontend_lead"))).singleElement()
                .satisfies(c -> assertThat(c).containsEntry("label", "confidential").containsEntry("categories", "{hr}")
                        .containsEntry("derived", "{" + draftClaim + "}"));
        assertThat(cases.view(org.tenant(), org.user("priya"), caseId).finalAnswer())
                .contains("Done, but we retest on Thursday.").doesNotContain("The checkout UI is done");
        assertThat(draftOutcome(caseId)).isEqualTo("edited");
    }

    @Test
    void theHolderDeclinesTheDraft() {
        UUID caseId = checkoutDraftedAt(2, CaseLimits.defaults());
        HumanTaskView request = awaitInbox("carol");

        humans.answer(org.tenant(), org.user("carol"), request.requestId(), "Not mine to answer.", true);

        assertThat(result(caseId).kind()).isEqualTo("partial");
        assertThat(taskState(caseId, "frontend_lead")).isEqualTo("declined");
        CaseView declinedDraft = cases.view(org.tenant(), org.user("priya"), caseId);
        assertThat(declinedDraft.finalAnswer()).doesNotContain("The checkout UI is done");
        assertThat(declinedDraft.gaps()).containsExactly(new GapView("frontend_lead", "declined", "Not mine to answer."));
        assertThat(draftOutcome(caseId)).isEqualTo("declined");
    }

    @Test
    void atL1TheHolderWritesTheAnswerAndCannotApproveTheNotes() {
        UUID caseId = checkoutDraftedAt(1, CaseLimits.defaults());
        HumanTaskView request = awaitInbox("carol");

        // AC5: notes are context, not an answer to approve.
        assertThatThrownBy(() -> humans.approve(org.tenant(), org.user("carol"), request.requestId()))
                .isInstanceOf(ConflictException.class);
        humans.answer(org.tenant(), org.user("carol"), request.requestId(), "Done.", false);

        assertThat(result(caseId).kind()).isEqualTo("answer");
        assertThat(org.query("""
                select c.label from claims c join responses r on r.id = c.response_id join tasks t on t.id = r.task_id
                where t.case_id = ? and t.assignee_node_id = ? and r.status = 'submitted'""",
                caseId, org.id("frontend_lead"))).singleElement()
                .satisfies(c -> assertThat(c).containsEntry("label", "confidential"));
        assertThat(draftOutcome(caseId)).isEqualTo("written");
    }

    @Test
    void aDraftNobodyApprovesIsEscalatedWithItsDraftAndTheManagerCanApproveIt() {
        UUID caseId = checkoutDraftedAt(2, new CaseLimits(4, 8, Duration.ofDays(1).toMillis(), HOUR.toMillis()));
        HumanTaskView first = awaitInbox("carol");
        UUID draftId = (UUID) draftOf(first.requestId()).get("id");

        temporal.sleep(HOUR.plusMinutes(1));
        await(() -> notices.stream().anyMatch(n -> n.requestId().equals(first.requestId()) && n.reminder()),
                "reminder sent");
        temporal.sleep(HOUR.plusMinutes(1));
        // priya, above carol, asked the question: it goes on up to maya (#22).
        HumanTaskView escalated = awaitInbox("maya");

        // AC7: the manager gets the same kind of request, with the same draft.
        assertThat(escalated.kind()).isEqualTo("approve_draft");
        assertThat(draftOf(escalated.requestId())).containsEntry("id", draftId);
        humans.approve(org.tenant(), org.user("maya"), escalated.requestId());

        assertThat(result(caseId).kind()).isEqualTo("answer");
        assertThat(frontendResponses(caseId)).singleElement()
                .satisfies(r -> assertThat(r).containsEntry("approved_by_user_id", org.id("maya")));
    }

    @Test
    void anL2DraftNobodyApprovesGoesUpMarkedAtTheDeadline() {
        UUID caseId = checkoutDraftedAt(2, new CaseLimits(4, 8, Duration.ofHours(6).toMillis(), HOUR.toMillis()));
        HumanTaskView request = awaitInbox("carol");

        // AC8: nobody acts; at the node's deadline the draft goes up as it is, marked, with no approver.
        assertThat(result(caseId).kind()).isEqualTo("answer");
        assertThat(frontendResponses(caseId)).extracting(r -> r.get("status"), r -> r.get("produced_by"),
                        r -> r.get("approved_by_user_id"))
                .containsExactly(tuple("draft", "hybrid", null), tuple("submitted", "agent", null));
        assertThat(cases.view(org.tenant(), org.user("priya"), caseId).finalAnswer())
                .contains("The checkout UI is done")
                .contains("Not reviewed: drafted by the agent at frontend_lead; nobody approved it before the deadline.");
        assertThat(taskState(caseId, "frontend_lead")).isEqualTo("submitted");
        assertThat(draftOutcome(caseId)).isEqualTo("released");

        // AC10: too late to approve now.
        assertThatThrownBy(() -> humans.approve(org.tenant(), org.user("carol"), request.requestId()))
                .isInstanceOf(ConflictException.class);
    }

    @Test
    void anL1QuestionNobodyAnswersTimesOutAndItsNotesNeverGoUp() {
        UUID caseId = checkoutDraftedAt(1, new CaseLimits(4, 8, Duration.ofHours(6).toMillis(), HOUR.toMillis()));
        awaitInbox("carol");

        assertThat(result(caseId).kind()).isEqualTo("partial");
        assertThat(taskState(caseId, "frontend_lead")).isEqualTo("timed_out");
        assertThat(cases.view(org.tenant(), org.user("priya"), caseId).finalAnswer())
                .doesNotContain("The checkout UI is done");
    }

    @Test
    void onlyTheRecipientActsOnADraftAndOnlyOnce() {
        UUID caseId = checkoutDraftedAt(2, CaseLimits.defaults());
        HumanTaskView request = awaitInbox("carol");

        assertThatThrownBy(() -> humans.approve(org.tenant(), org.user("sam"), request.requestId()))
                .isInstanceOf(NotFoundException.class);
        assertThatThrownBy(() -> humans.draft(org.tenant(), org.user("sam"), request.requestId()))
                .isInstanceOf(NotFoundException.class);
        assertThatThrownBy(() -> humans.answer(org.tenant(), org.user("priya"), request.requestId(), "Mine now.", false))
                .isInstanceOf(NotFoundException.class);

        humans.approve(org.tenant(), org.user("carol"), request.requestId());
        result(caseId);
        assertThatThrownBy(() -> humans.approve(org.tenant(), org.user("carol"), request.requestId()))
                .isInstanceOf(ConflictException.class);
        assertThatThrownBy(() -> humans.answer(org.tenant(), org.user("carol"), request.requestId(), "Again.", false))
                .isInstanceOf(ConflictException.class);
        assertThatThrownBy(() -> humans.draft(org.tenant(), org.user("carol"), request.requestId()))
                .isInstanceOf(ConflictException.class);
    }

    /** Priya asks at vp_eng; frontend_lead is hybrid at {@code level} and its agent drafts {@link #checkoutDraft}. */
    // ------------------------------------------------------------------ ADR-0024: partial drafts and gaps going up

    private static final GapView ACCESSIBILITY = new GapView("frontend_lead", "not_covered",
            "the outcome of the accessibility review");

    private static Map<String, Object> partialCheckoutDraft() {
        Map<String, Object> draft = new java.util.HashMap<>(checkoutDraft());
        draft.put("gaps", List.of("the outcome of the accessibility review"));
        return draft;
    }

    private UUID partialCheckoutDraftedAt(int level, CaseLimits limits) {
        hybrid("frontend_lead", level);
        agent = request -> request.input().contains("frontend_lead") ? partialCheckoutDraft() : defaultAgentAnswer();
        return cases.ask(org.tenant(), org.user("priya"), org.id("vp_eng"), "Is checkout ready?", limits);
    }

    @Test
    void anApprovedPartialDraftGoesUpPartialWithItsGaps() {   // AC8
        UUID caseId = partialCheckoutDraftedAt(2, CaseLimits.defaults());
        HumanTaskView request = awaitInbox("carol");
        assertThat(request.kind()).isEqualTo("approve_draft");
        assertThat(humans.draft(org.tenant(), org.user("carol"), request.requestId()).gaps())
                .containsExactly(ACCESSIBILITY);

        humans.approve(org.tenant(), org.user("carol"), request.requestId());

        assertThat(result(caseId).kind()).isEqualTo("partial");
        assertThat(draftOf(request.requestId())).containsEntry("kind", "partial").containsEntry("status", "submitted");
        CaseView view = cases.view(org.tenant(), org.user("priya"), caseId);
        assertThat(view.status()).isEqualTo("partially_answered");
        assertThat(view.gaps()).containsExactly(ACCESSIBILITY);
    }

    @Test
    void anEditedPartialDraftGoesUpAsAFullAnswer() {   // AC9
        UUID caseId = partialCheckoutDraftedAt(2, CaseLimits.defaults());
        HumanTaskView request = awaitInbox("carol");

        humans.answer(org.tenant(), org.user("carol"), request.requestId(), "Done, and accessibility passed.", false);

        assertThat(result(caseId).kind()).isEqualTo("answer");
        assertThat(org.query("""
                select r.kind, r.gaps::text as gaps from responses r join tasks t on t.id = r.task_id
                where t.case_id = ? and t.assignee_node_id = ? and r.status = 'submitted'""",
                caseId, org.id("frontend_lead"))).singleElement()
                .satisfies(r -> assertThat(r).containsEntry("kind", "answer").containsEntry("gaps", "[]"));
        assertThat(cases.view(org.tenant(), org.user("priya"), caseId).gaps()).isEmpty();
    }

    @Test
    void aPartialDraftReleasedAtTheDeadlineKeepsItsGaps() {   // AC10
        UUID caseId = partialCheckoutDraftedAt(2, new CaseLimits(4, 8, Duration.ofHours(6).toMillis(), HOUR.toMillis()));
        awaitInbox("carol");

        assertThat(result(caseId).kind()).isEqualTo("partial");
        CaseView view = cases.view(org.tenant(), org.user("priya"), caseId);
        assertThat(view.finalAnswer()).contains("Not reviewed: drafted by the agent at frontend_lead");
        assertThat(view.gaps()).containsExactly(ACCESSIBILITY);
        assertThat(draftOutcome(caseId)).isEqualTo("released");
    }

    @Test
    void aPartNobodyWasAskedAboutReachesTheAskerFromBelow() {   // ADR-0024 AC15, #48
        useRouterModel("muse-ember-1.1");
        routing = request -> {
            if (offers(request, "vp_eng")) {
                return delegate(Map.of("vp_eng", "Is the frontend ready? Also, who orders the laptops?"), "Engineering.");
            }
            return leavingOut("who orders the laptops?");
        };

        UUID caseId = cases.ask(org.tenant(), org.user("maya"), org.id("ceo"),
                "Is the frontend ready? Also, who orders the laptops?", CaseLimits.defaults());
        answer("carol", "It is ready.");

        assertThat(result(caseId).kind()).isEqualTo("partial");
        CaseView view = cases.view(org.tenant(), org.user("maya"), caseId);
        assertThat(view.status()).isEqualTo("partially_answered");
        assertThat(view.finalAnswer()).contains("It is ready.");
        assertThat(view.gaps()).containsExactly(new GapView("vp_eng", "not_asked", "who orders the laptops?"));
    }

    @Test
    void reportsLeftOutBecauseOfTheLimitAreAGap() {   // ADR-0024 AC19, #48: the model chose one and didn't mention the other
        useRouterModel("muse-ember-1.1");
        routing = request -> delegate(Map.of("frontend_lead", "Who in frontend is on holiday?"), "Leads know.");

        UUID caseId = cases.ask(org.tenant(), org.user("priya"), org.id("vp_eng"), "Who is on holiday next week?",
                new CaseLimits(4, 1, Duration.ofDays(1).toMillis(), HOUR.toMillis()));
        answer("carol", "Nobody on frontend.");

        assertThat(result(caseId).kind()).isEqualTo("partial");
        CaseView view = cases.view(org.tenant(), org.user("priya"), caseId);
        assertThat(view.status()).isEqualTo("partially_answered");
        assertThat(view.gaps()).containsExactly(new GapView("vp_eng", "not_covered",
                "has more reports than the 1 that one question may go to, so some were not asked"));
    }

    @Test
    void aPartWithoutTextIsKeptNextToTheLimit() {   // a node above needs it to know that this branch left a part out too
        useRouterModel("muse-ember-1.1");
        routing = request -> leavingOut("Who is on holiday in the backend team?");

        UUID caseId = cases.ask(org.tenant(), org.user("priya"), org.id("vp_eng"), "Who is on holiday next week?",
                new CaseLimits(4, 1, Duration.ofDays(1).toMillis(), HOUR.toMillis()));
        answer("carol", "Nobody on frontend.");
        result(caseId);

        assertThat(cases.view(org.tenant(), org.user("priya"), caseId).gaps()).extracting(GapView::reason)
                .containsExactly("not_asked", "not_covered");
    }

    @Test
    void aReportThatMayNotBeAskedIsNotLeftOutByTheLimit() {   // ADR-0024 AC19: the asker isn't told that it exists
        org.run(jdbc -> org.node(jdbc, "vp_new", "ceo", "zoe"));   // unknown to SpiceDB: the hop check refuses it
        useRouterModel("muse-ember-1.1");
        routing = request -> offers(request, "vp_eng")
                ? delegate(Map.of("vp_eng", "Engineering headcount?", "vp_sales", "Sales headcount?"), "Both.")
                : delegate(Map.of("frontend_lead", "Frontend headcount?", "backend_bot", "Backend headcount?"), "Both.");

        UUID caseId = cases.ask(org.tenant(), org.user("maya"), org.id("ceo"), "Headcount?",
                new CaseLimits(4, 2, Duration.ofDays(1).toMillis(), HOUR.toMillis()));
        answer("carol", "Frontend: 6.");
        answer("sam", "Sales: 6.");

        assertThat(result(caseId).kind()).isEqualTo("answer");
        assertThat(cases.view(org.tenant(), org.user("maya"), caseId).gaps()).isEmpty();
    }

    @Test
    void whatARouterWroteForALowerNodeNeverReachesTheAskerAsAGap() {   // ADR-0024 AC14, #48
        useRouterModel("muse-ember-1.1");
        String passedOn = "Is the frontend ready? Also, who covers for the CFO who leaves in May?";
        routing = request -> offers(request, "vp_eng") ? delegate(Map.of("vp_eng", passedOn), "Engineering.")
                : leavingOut("who covers for the CFO who leaves in May?");

        UUID caseId = cases.ask(org.tenant(), org.user("maya"), org.id("ceo"),
                "Is the frontend ready? Also, who orders the laptops?", CaseLimits.defaults());
        answer("carol", "It is ready.");

        assertThat(result(caseId).kind()).isEqualTo("partial");
        assertThat(cases.view(org.tenant(), org.user("maya"), caseId).gaps())
                .containsExactly(new GapView("vp_eng", "not_asked", ""));
    }

    @Test
    void aPartAnotherBranchWasAskedAboutIsNotAGap() {   // ADR-0024 AC18, #48
        useRouterModel("muse-ember-1.1");
        String both = "Is the frontend ready? Also, who orders the laptops?";
        routing = request -> offers(request, "vp_eng")
                ? delegate(Map.of("vp_eng", both, "vp_sales", both), "Either may know.")
                : leavingOut("who orders the laptops?");

        UUID caseId = cases.ask(org.tenant(), org.user("maya"), org.id("ceo"), both, CaseLimits.defaults());
        answer("carol", "It is ready.");
        answer("sam", "I order the laptops.");

        assertThat(result(caseId).kind()).isEqualTo("answer");
        assertThat(cases.view(org.tenant(), org.user("maya"), caseId).gaps()).isEmpty();
    }

    @Test
    void aReportMovedAwayWhileTheModelDecidesStartsRoutingAgain() {   // the reason may be about that report
        org.run(jdbc -> {
            org.node(jdbc, "sales_east", "vp_sales", "zoe");
            org.node(jdbc, "sales_ops", "vp_sales", "zoe");
        });
        syncAuthz();
        useRouterModel("muse-ember-1.1");
        routing = request -> {
            if (!offers(request, "sales_ops")) {
                return delegate(Map.of("sales_east", "Headcount in the east?"), "The east knows.");
            }
            org.run(jdbc -> jdbc.sql("update nodes set parent_id = ? where id = ?")
                    .param(org.id("vp_eng")).param(org.id("sales_ops")).update());
            syncAuthz();
            return delegate(Map.of("sales_ops", "Headcount?", "sales_east", "Headcount in the east?"),
                    "sales_ops plans the reorganisation.");
        };

        UUID caseId = cases.ask(org.tenant(), org.user("maya"), org.id("vp_sales"), "Headcount?",
                new CaseLimits(1, 2, Duration.ofDays(1).toMillis(), HOUR.toMillis()));
        answer("zoe", "East: 6.");

        assertThat(result(caseId).kind()).isEqualTo("answer");
        assertThat(cases.view(org.tenant(), org.user("maya"), caseId).tasks())
                .extracting(t -> t.nodeTitle(), t -> t.routingReason())
                .containsExactlyInAnyOrder(tuple("vp_sales", "LLM router: The east knows."),
                        tuple("sales_east", "the node has no reports to ask; asks the node's holder"));
    }

    @Test
    void whenNoReportMayBeAskedTheReasonDoesNotSaySo() {
        org.run(jdbc -> org.node(jdbc, "sales_ops", "vp_sales", "zoe"));   // unknown to SpiceDB, and the only report there
        UUID caseId = cases.ask(org.tenant(), org.user("maya"), org.id("ceo"), "Headcount?", CaseLimits.defaults());
        answer("carol", "Frontend: 6.");
        answer("sam", "Sales: 6.");

        assertThat(result(caseId).kind()).isEqualTo("answer");
        assertThat(cases.view(org.tenant(), org.user("maya"), caseId).tasks())
                .filteredOn(t -> t.nodeTitle().equals("vp_sales")).singleElement().satisfies(t ->
                        assertThat(t.routingReason()).isEqualTo("the node has no reports to ask; asks the node's holder"));
        assertThat(refusals(caseId)).containsExactly(org.id("sales_ops").toString());
    }

    /** The reports that authorization refused in this case, from the audit log. */
    private List<String> refusals(UUID caseId) {
        return org.query("""
                select a.details ->> 'refused' as refused from audit_events a join tasks t on t.id = a.object_id
                where t.case_id = ? and a.action = 'task.routed' and a.details ->> 'refused' is not null""", caseId)
                .stream().map(row -> (String) row.get("refused")).toList();
    }

    /** VP Engineering's router asks the frontend lead only, and says that it left {@code part} out. */
    private Map<String, Object> leavingOut(String part) {
        Map<String, Object> choice = new java.util.HashMap<>(
                delegate(Map.of("frontend_lead", "Is the frontend ready?"), "Frontend only."));
        choice.put("notAsked", List.of(part));
        return choice;
    }

    @Test
    void aGapTwoLevelsDownReachesTheAskerAndMakesTheCasePartial() {   // AC5
        agent = request -> request.input().contains("backend_bot") ? Map.of("answered", true,
                "answer", "The payment API passed load testing.", "confidence", 0.8, "declineReason", "",
                "gaps", List.of("the rollback plan"), "claims", List.of()) : defaultAgentAnswer();

        UUID caseId = cases.ask(org.tenant(), org.user("maya"), org.id("ceo"), "Is the launch on track?",
                CaseLimits.defaults());
        answer("carol", "Frontend is on track.");
        answer("sam", "Sales is ready.");

        assertThat(result(caseId).kind()).isEqualTo("partial");
        CaseView view = cases.view(org.tenant(), org.user("maya"), caseId);
        assertThat(view.status()).isEqualTo("partially_answered");
        assertThat(view.gaps()).containsExactly(new GapView("backend_bot", "not_covered", "the rollback plan"));
        assertThat(view.tasks()).filteredOn(t -> t.nodeTitle().equals("vp_eng")).singleElement()
                .satisfies(t -> assertThat(t.state()).isEqualTo("submitted"));
    }

    private UUID checkoutDraftedAt(int level, CaseLimits limits) {
        hybrid("frontend_lead", level);
        agent = request -> request.input().contains("frontend_lead") ? checkoutDraft() : defaultAgentAnswer();
        return cases.ask(org.tenant(), org.user("priya"), org.id("vp_eng"), "Is checkout ready?", limits);
    }

    private List<Map<String, Object>> frontendResponses(UUID caseId) {
        return org.query("""
                select r.id, r.status, r.produced_by, r.approved_by_user_id, r.autonomy_level, r.answer
                from responses r join tasks t on t.id = r.task_id
                where t.case_id = ? and t.assignee_node_id = ? order by r.version""", caseId, org.id("frontend_lead"));
    }

    /** How the person handled frontend_lead's draft, as audited (FR-C5). */
    private String draftOutcome(UUID caseId) {
        return (String) org.query("""
                select a.details ->> 'draftOutcome' as outcome from audit_events a
                join tasks t on t.assignee_node_id = a.actor_node_id
                where t.case_id = ? and t.assignee_node_id = ? and a.action = 'response.submitted'""",
                caseId, org.id("frontend_lead")).getFirst().get("outcome");
    }

    private void hybrid(String node, int level) {
        org.run(jdbc -> jdbc.sql("""
                        insert into node_bindings (node_id, tenant_id, kind, autonomy_level, llm_provider_id)
                        values (?, ?, 'hybrid', ?, ?)""")
                .params(org.id(node), org.tenant().value(), level, org.id("llm")).update());
    }

    /** The response a human request shows: the draft to approve, or the notes. */
    private Map<String, Object> draftOf(UUID requestId) {
        return org.query("""
                select r.id, r.kind, r.status, r.produced_by, r.autonomy_level, r.answer, r.approved_by_user_id
                from hitl_requests h join responses r on r.id = h.draft_response_id where h.id = ?""", requestId)
                .getFirst();
    }

    private String taskState(UUID caseId, String node) {
        return (String) org.query("select state from tasks where case_id = ? and assignee_node_id = ?", caseId,
                org.id(node)).getFirst().get("state");
    }

    /** The alias (c1, c2, ...) the aggregation request gives the claim with this text. */
    private static String alias(LlmRequest request, String claimText) {
        return Pattern.compile("<claim id=\"(c\\d+)\">" + Pattern.quote(claimText) + "</claim>")
                .matcher(request.input()).results().map(match -> match.group(1)).findFirst()
                .orElseThrow(() -> new AssertionError("no claim '" + claimText + "' in " + request.input()));
    }

    private List<LlmRequest> routingRequests() {
        return model.requests().stream().filter(request -> request.output().name().equals("routing_decision")).toList();
    }

    private void useRouterModel(String model) {
        org.run(jdbc -> jdbc.sql("update llm_providers set router_model = ?").param(model).update());
    }

    /** Whether the routing request offers {@code node} as a candidate (the schema lists the candidate ids). */
    @SuppressWarnings("unchecked")
    private boolean offers(LlmRequest request, String node) {
        Map<String, Object> properties = (Map<String, Object>) request.output().schema().get("properties");
        Map<String, Object> items = (Map<String, Object>) ((Map<String, Object>) properties.get("targets")).get("items");
        Map<String, Object> nodeId = (Map<String, Object>) ((Map<String, Object>) items.get("properties")).get("nodeId");
        return ((List<Object>) nodeId.get("enum")).contains(org.id(node).toString());
    }

    private Map<String, Object> delegate(Map<String, String> questions, String reason) {
        List<Map<String, Object>> targets = questions.entrySet().stream()
                .map(e -> Map.<String, Object>of("nodeId", org.id(e.getKey()).toString(), "question", e.getValue()))
                .toList();
        return Map.of("action", "delegate", "targets", targets, "reason", reason);
    }

    // ------------------------------------------------------------------ helpers

    private void answer(String person, String text) {
        HumanTaskView request = awaitInbox(person);
        humans.answer(org.tenant(), org.user(person), request.requestId(), text, false);
    }

    private HumanTaskView awaitInbox(String person) {
        AtomicReference<List<HumanTaskView>> inbox = new AtomicReference<>(List.of());
        await(() -> !inbox.updateAndGet(previous -> humans.inbox(org.tenant(), org.user(person))).isEmpty(),
                person + "'s inbox");
        return inbox.get().getFirst();
    }

    private TaskOutcome result(UUID caseId) {
        return temporal.getWorkflowClient().newUntypedWorkflowStub(WorkflowIds.forCase(caseId))
                .getResult(TaskOutcome.class);
    }

    private static void await(BooleanSupplier condition, String what) {
        Instant deadline = Instant.now().plusSeconds(15);
        while (!condition.getAsBoolean()) {
            if (Instant.now().isAfter(deadline)) {
                throw new AssertionError("timed out waiting for " + what);
            }
            try {
                Thread.sleep(50);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new AssertionError(e);
            }
        }
    }

    private record Org(TenantId tenant, Map<String, UUID> ids, TenantTransactions transactions) {

        static Org seed(DataSource dataSource, TenantTransactions transactions) {
            TenantId tenant = TenantId.generate();
            Org org = new Org(tenant, new HashMap<>(), transactions);
            JdbcClient.create(dataSource).sql("insert into tenants (id, slug, name) values (?, ?, 'Acme')")
                    .params(tenant.value(), "acme-" + tenant.value().toString().substring(24)).update();
            org.run(jdbc -> {
                for (String person : new String[] {"maya", "priya", "carol", "sam", "zoe"}) {
                    jdbc.sql("insert into users (id, tenant_id, email, display_name) values (?, ?, ?, ?)")
                            .params(org.id(person), tenant.value(), person + "@acme.test", person).update();
                }
                jdbc.sql("insert into graphs (id, tenant_id, kind, name) values (?, ?, 'canonical', 'Acme')")
                        .params(org.id("acme_org"), tenant.value()).update();
                jdbc.sql("insert into llm_providers (id, tenant_id, name, api_style, base_url, secret_ref, default_model) values (?, ?, 'test', 'openai_compatible', 'http://llm.test/v1', 'env:TEST_LLM_KEY', 'muse-spark-1.3')")
                        .params(org.id("llm"), tenant.value()).update();
                org.node(jdbc, "ceo", null, "maya");
                org.node(jdbc, "vp_eng", "ceo", "priya");
                org.node(jdbc, "vp_sales", "ceo", "sam");
                org.node(jdbc, "backend_bot", "vp_eng", null);
                org.node(jdbc, "frontend_lead", "vp_eng", "carol");
                jdbc.sql("insert into node_bindings (node_id, tenant_id, kind, autonomy_level, llm_provider_id) values (?, ?, 'agent', 4, ?)")
                        .params(org.id("backend_bot"), tenant.value(), org.id("llm")).update();
            });
            return org;
        }

        UUID id(String name) {
            return ids.computeIfAbsent(name, n -> Uuid7.generate());
        }

        UserId user(String name) {
            return new UserId(id(name));
        }

        void run(Consumer<JdbcClient> work) {
            transactions.runInTenant(tenant, work);
        }

        List<Map<String, Object>> query(String sql, Object... params) {
            return transactions.inTenant(tenant, jdbc -> jdbc.sql(sql).params(params).query().listOfRows());
        }

        private void node(JdbcClient jdbc, String name, String parent, String holder) {
            jdbc.sql("insert into nodes (id, tenant_id, graph_id, parent_id, title) values (?, ?, ?, ?, ?)")
                    .params(id(name), tenant.value(), id("acme_org"), parent == null ? null : id(parent), name).update();
            if (holder != null) {
                jdbc.sql("""
                                insert into node_assignments (id, tenant_id, node_id, user_id, kind, starts_at)
                                values (?, ?, ?, ?, 'holder', now() - interval '30 days')""")
                        .params(Uuid7.generate(), tenant.value(), id(name), id(holder)).update();
            }
        }
    }
}
