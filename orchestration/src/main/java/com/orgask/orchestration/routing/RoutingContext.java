package com.orgask.orchestration.routing;

import com.orgask.graph.GraphNode;
import com.orgask.graph.NodeBinding;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * Everything the router may look at for one task.
 *
 * @param candidates nodes this task may delegate to, already excluding nodes on the task's path (cycle guard)
 * @param holder     the user holding {@code node} now
 * @param asker      the user who opened the case
 */
public record RoutingContext(
        String question,
        GraphNode node,
        NodeBinding binding,
        Optional<UUID> holder,
        List<GraphNode> candidates,
        int depth,
        int maxDepth,
        int maxFanOut,
        UUID asker) {

    public RoutingContext {
        Objects.requireNonNull(question, "question");
        Objects.requireNonNull(node, "node");
        Objects.requireNonNull(binding, "binding");
        Objects.requireNonNull(holder, "holder");
        candidates = List.copyOf(candidates);
        Objects.requireNonNull(asker, "asker");
    }

    public boolean isRoot() {
        return depth == 0;
    }
}
