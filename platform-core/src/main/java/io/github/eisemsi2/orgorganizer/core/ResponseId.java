package io.github.eisemsi2.orgorganizer.core;

import java.util.Objects;
import java.util.UUID;

/** Id of a response. */
public record ResponseId(UUID value) {

    public ResponseId {
        Objects.requireNonNull(value, "value");
    }

    public static ResponseId of(String value) {
        return new ResponseId(UUID.fromString(value));
    }

    public static ResponseId generate() {
        return new ResponseId(Uuid7.generate());
    }

    @Override
    public String toString() {
        return value.toString();
    }
}
