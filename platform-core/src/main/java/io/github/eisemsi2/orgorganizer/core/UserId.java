package io.github.eisemsi2.orgorganizer.core;

import java.util.Objects;
import java.util.UUID;

/** Id of a user. */
public record UserId(UUID value) {

    public UserId {
        Objects.requireNonNull(value, "value");
    }

    public static UserId of(String value) {
        return new UserId(UUID.fromString(value));
    }

    public static UserId generate() {
        return new UserId(Uuid7.generate());
    }

    @Override
    public String toString() {
        return value.toString();
    }
}
