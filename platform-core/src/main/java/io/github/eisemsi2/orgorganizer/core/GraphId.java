package io.github.eisemsi2.orgorganizer.core;

import java.util.Objects;
import java.util.UUID;

/** Id of a graph. */
public record GraphId(UUID value) {

    public GraphId {
        Objects.requireNonNull(value, "value");
    }

    public static GraphId of(String value) {
        return new GraphId(UUID.fromString(value));
    }

    public static GraphId generate() {
        return new GraphId(Uuid7.generate());
    }

    @Override
    public String toString() {
        return value.toString();
    }
}
