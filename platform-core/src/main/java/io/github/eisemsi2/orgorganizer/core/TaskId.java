package io.github.eisemsi2.orgorganizer.core;

import java.util.Objects;
import java.util.UUID;

/** Id of a task. */
public record TaskId(UUID value) {

    public TaskId {
        Objects.requireNonNull(value, "value");
    }

    public static TaskId of(String value) {
        return new TaskId(UUID.fromString(value));
    }

    public static TaskId generate() {
        return new TaskId(Uuid7.generate());
    }

    @Override
    public String toString() {
        return value.toString();
    }
}
