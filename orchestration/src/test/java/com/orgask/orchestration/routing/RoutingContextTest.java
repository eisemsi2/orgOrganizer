package com.orgask.orchestration.routing;

import static org.assertj.core.api.Assertions.assertThat;

import com.orgask.graph.BindingKind;
import com.orgask.graph.GraphNode;
import com.orgask.graph.NodeBinding;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

/** ADR-0024 AC19: what an answer says about reports that weren't asked (#48). */
class RoutingContextTest {

    private static final String SAID = "has more reports than the 8 that one question may go to, so some were not asked";

    @Test
    void reachingTheLimitWithMoreReportsLeftIsSaid() {
        RoutingContext context = context(12, 8);

        assertThat(context.leftOut(first(8, context), report -> true)).contains(SAID);
    }

    @Test
    void choosingFewerOnPurposeOrAskingEveryoneIsNotAGap() {
        RoutingContext twelve = context(12, 8);
        RoutingContext eight = context(8, 8);
        RoutingContext three = context(3, 8);

        assertThat(twelve.leftOut(first(2, twelve), report -> true)).isEmpty();
        assertThat(eight.leftOut(first(8, eight), report -> true)).isEmpty();
        assertThat(three.leftOut(first(3, three), report -> true)).isEmpty();
    }

    @Test
    void nothingShowsThatAuthorizationRefusedAReport() {   // it would tell the asker that the report exists
        RoutingContext nine = context(9, 8);
        UUID ninth = nine.candidates().getLast().id();
        assertThat(nine.leftOut(first(8, nine), report -> !report.equals(ninth))).as("only the ninth is left, and refused")
                .isEmpty();

        RoutingContext twelve = context(12, 8);
        UUID chosen = twelve.candidates().getFirst().id();
        assertThat(twelve.leftOut(first(8, twelve), report -> !report.equals(chosen))).as("the same words as without a refusal")
                .contains(SAID);
    }

    private static List<RoutingDecision.Target> first(int count, RoutingContext context) {
        return context.candidates().stream().limit(count).map(node -> new RoutingDecision.Target(node.id(), "Q?")).toList();
    }

    private static RoutingContext context(int reports, int maxFanOut) {
        return new RoutingContext("Q?", "Q?", node(), new NodeBinding(BindingKind.HUMAN, 0, Optional.empty(), Optional.empty(),
                Optional.empty()), Optional.empty(), IntStream.range(0, reports).mapToObj(i -> node()).toList(), 0, 4,
                maxFanOut, UUID.randomUUID(), Map.of());
    }

    private static GraphNode node() {
        return new GraphNode(UUID.randomUUID(), UUID.randomUUID(), null, "Lead", true);
    }
}
