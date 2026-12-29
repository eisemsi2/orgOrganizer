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

    @Test
    void reachingTheLimitWithMoreReportsLeftIsSaid() {
        assertThat(context(12, 8).leftOut(8, 8))
                .contains("asked only 8 of its 12 reports, because one question goes to at most 8");
        assertThat(context(12, 8).leftOut(8, 7)).as("one of the eight couldn't be asked")
                .contains("asked only 7 of its 12 reports, because one question goes to at most 8");
    }

    @Test
    void choosingFewerOnPurposeOrAskingEveryoneIsNotAGap() {
        assertThat(context(12, 8).leftOut(2, 2)).isEmpty();
        assertThat(context(8, 8).leftOut(8, 8)).isEmpty();
        assertThat(context(3, 8).leftOut(3, 3)).isEmpty();
    }

    @Test
    void aReportRefusedByAuthorizationIsNotReported() {   // it would tell the asker that the report exists
        assertThat(context(3, 8).leftOut(3, 2)).isEmpty();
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
