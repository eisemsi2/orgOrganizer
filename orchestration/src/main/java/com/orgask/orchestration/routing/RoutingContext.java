package com.orgask.orchestration.routing;

import com.orgask.graph.GraphNode;
import com.orgask.graph.NodeBinding;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Predicate;

/**
 * Everything the router may look at for one task.
 *
 * @param originalQuestion what the asker asked; below the origin, {@code question} is what a router made of it
 * @param candidates nodes this task may delegate to, already excluding nodes on the task's path (cycle guard) and, once
 *                   {@link #askable}, those this node may not ask
 * @param holder     the user holding {@code node} now
 * @param asker      the user who opened the case
 * @param charters   charter summaries of {@code node} and the candidates, by node id; a node without a charter is absent
 */
public record RoutingContext(
        String question,
        String originalQuestion,
        GraphNode node,
        NodeBinding binding,
        Optional<UUID> holder,
        List<GraphNode> candidates,
        int depth,
        int maxDepth,
        int maxFanOut,
        UUID asker,
        Map<UUID, String> charters) {

    public RoutingContext {
        Objects.requireNonNull(question, "question");
        Objects.requireNonNull(originalQuestion, "originalQuestion");
        Objects.requireNonNull(node, "node");
        Objects.requireNonNull(binding, "binding");
        Objects.requireNonNull(holder, "holder");
        candidates = List.copyOf(candidates);
        Objects.requireNonNull(asker, "asker");
        charters = Map.copyOf(charters);
    }

    /** The charter summary of {@code nodeId}, if it has one. */
    public Optional<String> charter(UUID nodeId) {
        return Optional.ofNullable(charters.get(nodeId));
    }

    /** The same context with only the reports this node may ask, so that nothing about the others reaches a router. */
    public RoutingContext askable(Predicate<UUID> mayAsk) {
        List<GraphNode> askable = candidates.stream().filter(candidate -> mayAsk.test(candidate.id())).toList();
        Map<UUID, String> known = new HashMap<>(charters);
        candidates.stream().filter(candidate -> !askable.contains(candidate)).forEach(refused -> known.remove(refused.id()));
        return new RoutingContext(question, originalQuestion, node, binding, holder, askable, depth, maxDepth, maxFanOut,
                asker, known);
    }

    /** The same context without candidates: the node must handle the question itself. */
    public RoutingContext withoutCandidates() {
        return new RoutingContext(question, originalQuestion, node, binding, holder, List.of(), depth, maxDepth, maxFanOut,
                asker, charters);
    }

    /**
     * What the asker is told when the fan-out limit left reports out (ADR-0024 §3b). Whether those mattered isn't known: a
     * model that is told the limit chooses that many and doesn't mention the rest.
     */
    public Optional<String> leftOut(List<RoutingDecision.Target> chosen) {
        return chosen.size() < maxFanOut || candidates.size() <= maxFanOut ? Optional.empty()
                : Optional.of("has more reports than the %d that one question may go to, so some were not asked"
                        .formatted(maxFanOut));
    }

    public boolean isRoot() {
        return depth == 0;
    }
}
