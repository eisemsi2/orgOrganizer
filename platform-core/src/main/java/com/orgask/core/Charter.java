package com.orgask.core;

import java.util.Objects;
import java.util.Optional;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * What a position answers, in the three parts of an org file (ADR-0027).
 *
 * @param leavesToOthers topics that others answer, and who
 * @param knows          facts; an agent knows nothing else
 */
public record Charter(String answers, Optional<String> leavesToOthers, Optional<String> knows) {

    public Charter {
        Objects.requireNonNull(leavesToOthers, "leavesToOthers");
        Objects.requireNonNull(knows, "knows");
    }

    /** What routers and agents read. */
    public String summary() {
        return Stream.of(Optional.of(answers), leavesToOthers.map("Leaves to others: "::concat),
                knows.map("Knows: "::concat)).flatMap(Optional::stream).collect(Collectors.joining("\n"));
    }
}
