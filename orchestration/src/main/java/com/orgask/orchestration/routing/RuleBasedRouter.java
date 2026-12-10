package com.orgask.orchestration.routing;

import com.orgask.graph.GraphNode;
import java.util.List;
import java.util.Locale;

/**
 * Deterministic v0 router, used until the LLM router (charter similarity + LLM choice) exists:
 * <ol>
 *   <li>A node with reports, below the depth limit, delegates the question unchanged to its reports
 *       (oldest first, capped at the fan-out limit).</li>
 *   <li>Otherwise an agent node answers itself, and a human or hybrid node asks its holder.</li>
 *   <li>A node nobody holds, or with a binding kind not supported yet, declines.</li>
 * </ol>
 * The asker is never asked their own question.
 */
public final class RuleBasedRouter implements Router {

    @Override
    public Routed route(RoutingContext context) {
        return Routed.byRules(decide(context));
    }

    private static RoutingDecision decide(RoutingContext context) {
        if (!context.candidates().isEmpty() && context.depth() < context.maxDepth()) {
            return delegate(context);
        }
        return switch (context.binding().kind()) {
            case AGENT -> new RoutingDecision.AnswerWithAgent(
                    leafReason(context) + "; the node's agent answers");
            case HUMAN, HYBRID -> askHolder(context);
            case VACANT -> new RoutingDecision.Decline("the node is vacant");
            case INTEGRATION, EXTERNAL_AGENT -> new RoutingDecision.Decline(
                    "%s bindings are not supported yet".formatted(context.binding().kind().name().toLowerCase(Locale.ROOT)));
        };
    }

    private static RoutingDecision delegate(RoutingContext context) {
        List<GraphNode> chosen = context.candidates().stream().limit(context.maxFanOut()).toList();
        List<RoutingDecision.Target> targets = chosen.stream()
                .map(node -> new RoutingDecision.Target(node.id(), context.question()))
                .toList();
        String reason = "rule-based routing: asks all %d direct report%s".formatted(
                chosen.size(), chosen.size() == 1 ? "" : "s");
        if (chosen.size() < context.candidates().size()) {
            reason += " (capped at the fan-out limit of %d; %d not asked)".formatted(
                    context.maxFanOut(), context.candidates().size() - chosen.size());
        }
        return new RoutingDecision.Delegate(targets, reason);
    }

    private static RoutingDecision askHolder(RoutingContext context) {
        if (context.holder().isEmpty()) {
            return new RoutingDecision.Decline(leafReason(context) + " and nobody holds the node");
        }
        if (context.holder().get().equals(context.asker())) {
            return new RoutingDecision.Decline(leafReason(context) + " and its holder is the asker");
        }
        return new RoutingDecision.AskHuman(context.holder().get(), leafReason(context) + "; asks the node's holder");
    }

    private static String leafReason(RoutingContext context) {
        return context.candidates().isEmpty()
                ? "the node has no reports to ask"
                : "the depth limit of %d is reached".formatted(context.maxDepth());
    }
}
