package io.github.eisemsi2.orgorganizer.authz;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

/** Low-level relationship access, used by the outbox relay. Not for request-handling code. */
public interface RelationshipStore {

    /** All current relationships whose resource is {@code resource} (fully consistent). */
    List<Relationship> read(ObjectRef resource);

    /**
     * Upserts {@code touch} and removes {@code delete} atomically.
     *
     * @return the revision of the write, or empty if there was nothing to write
     */
    Optional<ZedToken> write(Collection<Relationship> touch, Collection<Relationship> delete);
}
