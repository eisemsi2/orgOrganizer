package com.orgask.orchestration.routing;

import com.orgask.graph.GraphNode;
import com.orgask.graph.NodeBinding;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * Everything the router may look at for one task.
 *
 * @param originalQuestion what the asker asked; below the origin, {@code question} is what a router made of it
 * @param candidates nodes this task may delegate to, already excluding nodes on the task's path (cycle guard)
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

    /** The same context without candidates: the node must handle the question itself. */
    public RoutingContext withoutCandidates() {
        return new RoutingContext(question, originalQuestion, node, binding, holder, List.of(), depth, maxDepth, maxFanOut,
                asker, charters);
    }

    /**
     * What the asker is told when the fan-out limit was reached and the node has more reports (ADR-0024 §3b). Whether
     * the others mattered isn't known: a model that is told the limit chooses that many and doesn't mention the rest.
     *
     * @param chosen how many reports the router chose
     * @param asked  how many of them are asked, after authorization
     */
    public Optional<String> leftOut(int chosen, int asked) {
        return chosen < maxFanOut || candidates.size() <= maxFanOut ? Optional.empty()
                : Optional.of("asked only %d of its %d reports, because one question goes to at most %d".formatted(
                        asked, candidates.size(), maxFanOut));
    }

    public boolean isRoot() {
        return depth == 0;
    }
}
