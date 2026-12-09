package io.github.eisemsi2.orgorganizer.core;

import java.util.Objects;
import java.util.UUID;

/** Id of a tenant. */
public record TenantId(UUID value) {

    public TenantId {
        Objects.requireNonNull(value, "value");
    }

    public static TenantId of(String value) {
        return new TenantId(UUID.fromString(value));
    }

    public static TenantId generate() {
        return new TenantId(Uuid7.generate());
    }

    @Override
    public String toString() {
        return value.toString();
    }
}
