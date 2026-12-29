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

        assertThat(context.leftOut(first(8, context))).contains(SAID);
    }

    @Test
    void choosingFewerOnPurposeOrAskingEveryoneIsNotAGap() {
        RoutingContext twelve = context(12, 8);
        RoutingContext eight = context(8, 8);
        RoutingContext three = context(3, 8);

        assertThat(twelve.leftOut(first(2, twelve))).isEmpty();
        assertThat(eight.leftOut(first(8, eight))).isEmpty();
        assertThat(three.leftOut(first(3, three))).isEmpty();
    }

    @Test
    void aReportTheNodeMayNotAskIsNotLeftOutByTheLimit() {   // it would tell the asker that the report exists
        RoutingContext nine = context(9, 8);
        UUID ninth = nine.candidates().getLast().id();

        assertThat(nine.askable(report -> !report.equals(ninth)).leftOut(first(8, nine))).isEmpty();
    }

    @Test
    void aReportTheNodeMayNotAskIsGoneWithItsCharter() {
        GraphNode allowed = node();
        GraphNode refused = node();
        RoutingContext context = new RoutingContext("Q?", "Q?", node(), new NodeBinding(BindingKind.HUMAN, 0,
                Optional.empty(), Optional.empty(), Optional.empty()), Optional.empty(), List.of(allowed, refused), 0, 4, 8,
                UUID.randomUUID(), Map.of(allowed.id(), "Owns the API.", refused.id(), "Plans the reorganisation."));

        RoutingContext askable = context.askable(report -> report.equals(allowed.id()));

        assertThat(askable.candidates()).containsExactly(allowed);
        assertThat(askable.charter(allowed.id())).contains("Owns the API.");
        assertThat(askable.charter(refused.id())).isEmpty();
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
