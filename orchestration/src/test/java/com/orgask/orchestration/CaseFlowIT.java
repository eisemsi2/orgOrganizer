package com.orgask.orchestration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.entry;
import static org.assertj.core.api.Assertions.tuple;

import com.orgask.authz.AuthzSchema;
import com.orgask.authz.spicedb.SpiceDbClient;
import com.orgask.authz.sync.AuthzOutboxRelay;
import com.orgask.core.TenantId;
import com.orgask.core.UserId;
import com.orgask.core.Uuid7;
import com.orgask.orchestration.agents.LlmAgentAnswerer;
import com.orgask.orchestration.aggregation.Aggregator;
import com.orgask.orchestration.notify.CaseResultNotice;
import com.orgask.orchestration.notify.HumanTaskNotice;
import com.orgask.llm.EnvSecretResolver;
import com.orgask.llm.LlmException;
import com.orgask.llm.LlmRequest;
import com.orgask.orchestration.models.Aggregators;
import com.orgask.orchestration.models.ModelClients;
import com.orgask.orchestration.models.Routers;
import com.orgask.orchestration.routing.RuleBasedRouter;
import com.orgask.orchestration.workflow.CaseActivitiesImpl;
import com.orgask.orchestration.workflow.CaseLimits;
import com.orgask.orchestration.workflow.OrchestrationWorker;
import com.orgask.orchestration.workflow.TaskOutcome;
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
import java.util.Queue;
import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedQueue;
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
    private CaseService cases;
    private HumanTaskService humans;
    private final Queue<HumanTaskNotice> notices = new ConcurrentLinkedQueue<>();
    /** When set, every notification fails (ADR-0020 AC15). */
    private volatile boolean failNotices;
    /** Results told to askers (FR-B13), and whether telling them fails. */
    private final Queue<CaseResultNotice> results = new ConcurrentLinkedQueue<>();
    private volatile boolean failResults;
    /** What the routing model answers, once a test sets a router model on the tenant's provider. */
    private volatile Function<LlmRequest, Map<String, Object>> routing = request -> Map.of("action", "decline",
            "targets", List.of(), "reason", "unscripted");
    /** What backend_bot's model answers. */
    private volatile Function<LlmRequest, Map<String, Object>> agent = request -> Map.of("answered", true,
            "answer", "3 services, 2 engineers on call.", "confidence", 0.8, "declineReason", "",
            "claims", List.of(Map.of("text", "2 engineers on call", "label", "confidential", "categories", List.of("hr"))));
    /** What the aggregating model answers; by default nothing usable, so aggregation falls back to rules. */
    private volatile Function<LlmRequest, Map<String, Object>> aggregation = request -> Map.of("claims", List.of(),
            "conflicts", List.of());
    /** The tenant's model: one fake for every use, told apart by the output schema the request asks for. */
    private final FakeLlmClient model = new FakeLlmClient(request -> switch (request.output().name()) {
        case "agent_answer" -> agent.apply(request);
        case "aggregated_answer" -> aggregation.apply(request);
        default -> routing.apply(request);
    });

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
        AuthzOutboxRelay relay = new AuthzOutboxRelay(transactions, spiceDb);
        while (relay.processPending(org.tenant(), 1000).outboxRows() > 0) {
            // drain
        }

        temporal = TestWorkflowEnvironment.newInstance();
        ModelClients modelClients = new ModelClients(new EnvSecretResolver(Map.of("TEST_LLM_KEY", "sk-test")::get),
                endpoint -> model);
        OrchestrationWorker.register(temporal.getWorkerFactory(), new CaseActivitiesImpl(transactions, spiceDb,
                new Routers(modelClients, new RuleBasedRouter()), new Aggregators(modelClients, new Aggregator()),
                new LlmAgentAnswerer(modelClients::client),
                notice -> {
                    if (failNotices) {
                        throw new IllegalStateException("chat is down");   // not retried: fails the activity at once
                    }
                    notices.add(notice);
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
        humans = new HumanTaskService(transactions, temporal.getWorkflowClient());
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
                .doesNotContain("No answer from");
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
        UUID caseId = cases.ask(org.tenant(), org.user("priya"), org.id("vp_eng"), "Release blockers?",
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

        humans.answer(org.tenant(), org.user("priya"), escalated.requestId(), "No blockers on frontend.", false);
        TaskOutcome outcome = result(caseId);

        assertThat(outcome.kind()).isEqualTo("answer");
        assertThat(cases.view(org.tenant(), org.user("priya"), caseId).finalAnswer()).contains("No blockers on frontend.");
        assertThat(org.query("select approved_by_user_id from responses r join tasks t on t.id = r.task_id "
                + "join nodes n on n.id = t.assignee_node_id where t.case_id = ? and n.title = 'frontend_lead'", caseId))
                .singleElement().satisfies(row -> assertThat(row.get("approved_by_user_id")).isEqualTo(org.id("priya")));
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
        assertThat(view.finalAnswer()).contains("On track.").contains("No answer from:")
                .contains("vp_sales (no answer before the deadline)");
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
                .satisfies(t -> assertThat(t.routingReason()).contains("asks all 3 direct reports")
                        .contains("1 refused by authorization"));
        assertThat(humans.inbox(org.tenant(), org.user("zoe"))).isEmpty();
    }

    @Test
    void theAskerIsNeverAskedTheirOwnQuestion() {
        UUID caseId = cases.ask(org.tenant(), org.user("sam"), org.id("vp_sales"), "Pipeline?", CaseLimits.defaults());

        assertThat(result(caseId).kind()).isEqualTo("declined");
        CaseView view = cases.view(org.tenant(), org.user("sam"), caseId);
        assertThat(view.status()).isEqualTo("failed");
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
    void aRouterModelCannotBypassTheHopCheck() {
        useRouterModel("muse-ember-1.1");
        org.run(jdbc -> org.node(jdbc, "vp_new", "ceo", "zoe"));   // unknown to SpiceDB: the hop check refuses it
        routing = request -> delegate(Map.of("vp_new", "Headcount?", "vp_sales", "Sales headcount?"), "Both.");

        UUID caseId = cases.ask(org.tenant(), org.user("maya"), org.id("ceo"), "Headcount?",
                new CaseLimits(1, 8, Duration.ofDays(1).toMillis(), HOUR.toMillis()));
        answer("sam", "Sales: 6.");

        assertThat(result(caseId).kind()).isEqualTo("answer");
        CaseView view = cases.view(org.tenant(), org.user("maya"), caseId);
        assertThat(view.tasks()).extracting(CaseView.TaskView::nodeTitle).containsExactlyInAnyOrder("ceo", "vp_sales");
        assertThat(view.tasks()).filteredOn(t -> t.nodeTitle().equals("ceo")).singleElement()
                .satisfies(t -> assertThat(t.routingReason()).contains("1 refused by authorization"));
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
        assertThat(cases.view(org.tenant(), org.user("priya"), caseId).finalAnswer())
                .contains("None on frontend.").contains("declined: agent unavailable (configuration)");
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
        assertThat(view.finalAnswer()).contains("None on frontend.")
                .contains("declined: My charter does not cover release blockers.");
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
        assertThat(cases.view(org.tenant(), org.user("priya"), caseId).finalAnswer())
                .contains("declined: agent unavailable: no model configured");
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

        assertThat(timeouts).containsEntry("Route", 300L).containsEntry("Aggregate", 300L);
    }

    /** The audit details and response of the case's root aggregation. */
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
