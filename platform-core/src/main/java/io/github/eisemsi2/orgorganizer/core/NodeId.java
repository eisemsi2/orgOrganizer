package io.github.eisemsi2.orgorganizer.core;

import java.util.Objects;
import java.util.UUID;

/** Id of a node. */
public record NodeId(UUID value) {

    public NodeId {
        Objects.requireNonNull(value, "value");
    }

    public static NodeId of(String value) {
        return new NodeId(UUID.fromString(value));
    }

    public static NodeId generate() {
        return new NodeId(Uuid7.generate());
    }

    @Override
    public String toString() {
        return value.toString();
    }
}
