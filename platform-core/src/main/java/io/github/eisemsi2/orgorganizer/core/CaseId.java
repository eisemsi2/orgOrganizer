package io.github.eisemsi2.orgorganizer.core;

import java.util.Objects;
import java.util.UUID;

/** Id of a case. */
public record CaseId(UUID value) {

    public CaseId {
        Objects.requireNonNull(value, "value");
    }

    public static CaseId of(String value) {
        return new CaseId(UUID.fromString(value));
    }

    public static CaseId generate() {
        return new CaseId(Uuid7.generate());
    }

    @Override
    public String toString() {
        return value.toString();
    }
}
