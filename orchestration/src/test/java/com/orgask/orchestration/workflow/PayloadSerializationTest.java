package com.orgask.orchestration.workflow;

import static org.assertj.core.api.Assertions.assertThat;

import io.temporal.common.converter.DataConverter;
import io.temporal.common.converter.DefaultDataConverter;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * Every value that crosses the workflow boundary must survive Temporal's JSON round trip. A failure here
 * would otherwise show up as a workflow task that fails and retries forever.
 */
class PayloadSerializationTest {

    private static final DataConverter CONVERTER = DefaultDataConverter.newDefaultInstance();
    private static final CaseLimits LIMITS = CaseLimits.defaults();

    static Stream<Object> payloads() {
        UUID id = UUID.randomUUID();
        return Stream.of(
                LIMITS,
                new CaseInput(id, id, id, LIMITS, 1_700_000_000_000L),
                new TaskInput(id, id, id, 2, LIMITS, 1_700_000_000_000L, List.of(id, UUID.randomUUID())),
                new TaskOutcome(id, "answer", id),
                TaskOutcome.withoutResponse(id, "timed_out"),
                new RouteResult(RouteResult.DELEGATE, "reason", id, List.of(id), null, 0, 1_700_000_000_000L),
                new RouteResult(RouteResult.ASK_HUMAN, "reason", id, List.of(), id, 3_600_000, null),
                new HumanAnswer(id, id, "text", false),
                HumanAnswer.approval(id, id),
                new ReviewDecision(id, id, ReviewDecision.APPROVE, null),
                new ReviewDecision(id, id, ReviewDecision.REWRITE, "text"),
                new ReviewDecision(id, id, ReviewDecision.PER_CLAIM, null, List.of(
                        new ReviewDecision.ClaimDecision(id, "rewrite", "text"),
                        new ReviewDecision.ClaimDecision(id, "withhold", null))),
                AggregateResult.wentUp(new TaskOutcome(id, "answer", id)),
                AggregateResult.held(id, id, 3_600_000, "RELEASE_MARKED"),
                new Escalation(id, true, 3_600_000),
                Escalation.exhausted());
    }

    @ParameterizedTest
    @MethodSource("payloads")
    void roundTrips(Object payload) {
        Object copy = CONVERTER.fromPayload(CONVERTER.toPayload(payload).orElseThrow(), payload.getClass(),
                payload.getClass());
        assertThat(copy).isEqualTo(payload);
    }

    /** A route recorded before ADR-0022 has no child deadline; replaying it must read as "not set", not 0. */
    @Test
    void aRouteRecordedBeforeHoldsHasNoChildDeadline() {
        Map<String, Object> recorded = Map.of("action", RouteResult.DELEGATE, "reason", "r",
                "assigneeNode", UUID.randomUUID().toString(), "childTaskIds", List.of(), "slaMillis", 0);
        RouteResult route = CONVERTER.fromPayload(CONVERTER.toPayload(recorded).orElseThrow(), RouteResult.class,
                RouteResult.class);

        assertThat(route.childDeadlineEpochMillis()).isNull();
    }
}
