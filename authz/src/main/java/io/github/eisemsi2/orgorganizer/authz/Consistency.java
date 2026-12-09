package io.github.eisemsi2.orgorganizer.authz;

import java.util.Objects;

/** How fresh the data behind a permission check must be. See authz/README.md, section 6. */
public sealed interface Consistency {

    /** Fastest; may use slightly stale caches. Default for routine checks. */
    record MinimizeLatency() implements Consistency {}

    /** At least as fresh as the given write. Use after reorgs, offboarding, unsharing. */
    record AtLeastAsFresh(ZedToken token) implements Consistency {
        public AtLeastAsFresh {
            Objects.requireNonNull(token, "token");
        }
    }

    /** Latest data, no caches. Slowest; for maintenance and sync, not request paths. */
    record FullyConsistent() implements Consistency {}

    static Consistency minimizeLatency() {
        return new MinimizeLatency();
    }

    static Consistency atLeastAsFresh(ZedToken token) {
        return new AtLeastAsFresh(token);
    }

    static Consistency fullyConsistent() {
        return new FullyConsistent();
    }
}
