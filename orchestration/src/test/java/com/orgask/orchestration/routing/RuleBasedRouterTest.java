package com.orgask.orchestration.routing;

import static org.assertj.core.api.Assertions.assertThat;

import com.orgask.graph.BindingKind;
import com.orgask.graph.GraphNode;
import com.orgask.graph.NodeBinding;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class RuleBasedRouterTest {

    private static final UUID GRAPH = UUID.randomUUID();
    private static final UUID ASKER = UUID.randomUUID();
    private static final UUID HOLDER = UUID.randomUUID();
    private final RuleBasedRouter router = new RuleBasedRouter();

    @Test
    void delegatesToReportsBelowTheDepthLimit() {
        List<GraphNode> reports = List.of(node("a"), node("b"));
        RoutingDecision decision = route(context(reports, 0, 4, 8, binding(BindingKind.HUMAN), Optional.of(HOLDER)));

        assertThat(decision).isInstanceOfSatisfying(RoutingDecision.Delegate.class, delegate -> {
            assertThat(delegate.targets()).extracting(RoutingDecision.Target::nodeId)
                    .containsExactly(reports.get(0).id(), reports.get(1).id());
            assertThat(delegate.targets()).extracting(RoutingDecision.Target::question).containsOnly("Q?");
            assertThat(delegate.reason()).contains("2 direct reports");
        });
    }

    @Test
    void capsFanOutAndSaysSo() {
        List<GraphNode> reports = List.of(node("a"), node("b"), node("c"));
        RoutingDecision decision = route(context(reports, 0, 4, 2, binding(BindingKind.HUMAN), Optional.of(HOLDER)));

        assertThat(decision).isInstanceOfSatisfying(RoutingDecision.Delegate.class, delegate -> {
            assertThat(delegate.targets()).hasSize(2);
            assertThat(delegate.reason()).contains("fan-out limit of 2").contains("1 not asked");
        });
    }

    @Test
    void atTheDepthLimitAsksTheHolder() {
        RoutingDecision decision = route(
                context(List.of(node("a")), 2, 2, 8, binding(BindingKind.HUMAN), Optional.of(HOLDER)));

        assertThat(decision).isInstanceOfSatisfying(RoutingDecision.AskHuman.class, ask -> {
            assertThat(ask.userId()).isEqualTo(HOLDER);
            assertThat(ask.reason()).contains("depth limit of 2");
        });
    }

    @Test
    void leafAgentAnswersItself() {
        assertThat(route(context(List.of(), 1, 4, 8, binding(BindingKind.AGENT), Optional.empty())))
                .isInstanceOf(RoutingDecision.AnswerWithAgent.class);
    }

    @Test
    void hybridLeafAsksItsHolder() {
        assertThat(route(context(List.of(), 1, 4, 8, binding(BindingKind.HYBRID), Optional.of(HOLDER))))
                .isInstanceOf(RoutingDecision.AskHuman.class);
    }

    @Test
    void declinesWhenNobodyCanAnswer() {
        assertThat(route(context(List.of(), 1, 4, 8, binding(BindingKind.HUMAN), Optional.empty())))
                .isInstanceOfSatisfying(RoutingDecision.Decline.class,
                        d -> assertThat(d.reason()).contains("nobody holds the node"));
        assertThat(route(context(List.of(), 1, 4, 8, binding(BindingKind.VACANT), Optional.empty())))
                .isInstanceOf(RoutingDecision.Decline.class);
        assertThat(route(context(List.of(), 1, 4, 8, binding(BindingKind.EXTERNAL_AGENT), Optional.empty())))
                .isInstanceOfSatisfying(RoutingDecision.Decline.class,
                        d -> assertThat(d.reason()).contains("external_agent bindings are not supported"));
    }

    @Test
    void neverAsksTheAskerTheirOwnQuestion() {
        assertThat(route(context(List.of(), 0, 4, 8, binding(BindingKind.HUMAN), Optional.of(ASKER))))
                .isInstanceOfSatisfying(RoutingDecision.Decline.class,
                        d -> assertThat(d.reason()).contains("holder is the asker"));
    }

    private static RoutingContext context(List<GraphNode> candidates, int depth, int maxDepth, int maxFanOut,
            NodeBinding binding, Optional<UUID> holder) {
        return new RoutingContext("Q?", "Q?", node("self"), binding, holder, candidates, depth, maxDepth, maxFanOut, ASKER,
                Map.of());
    }

    private RoutingDecision route(RoutingContext context) {
        Routed routed = router.route(context);
        assertThat(routed.router()).isEqualTo(Routed.RULE_BASED);
        return routed.decision();
    }

    private static NodeBinding binding(BindingKind kind) {
        return new NodeBinding(kind, 0, Optional.empty(), Optional.empty(), Optional.empty());
    }

    private static GraphNode node(String title) {
        return new GraphNode(UUID.randomUUID(), GRAPH, null, title, true);
    }
}
