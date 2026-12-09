package com.orgask.graph;

import java.util.Objects;
import java.util.UUID;

/** A position in a graph. {@code parentId} is null for a graph's root. */
public record GraphNode(UUID id, UUID graphId, UUID parentId, String title, boolean active) {

    public GraphNode {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(graphId, "graphId");
        Objects.requireNonNull(title, "title");
    }
}
