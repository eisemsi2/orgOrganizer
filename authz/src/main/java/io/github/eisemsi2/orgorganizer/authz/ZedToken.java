package io.github.eisemsi2.orgorganizer.authz;

import java.util.Objects;

/**
 * Opaque SpiceDB revision token. Store the token returned by a write and pass it to
 * {@link Consistency#atLeastAsFresh(ZedToken)} so later checks see that write.
 */
public record ZedToken(String value) {
    public ZedToken {
        Objects.requireNonNull(value, "value");
    }
}
