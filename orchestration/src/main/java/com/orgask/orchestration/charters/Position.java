package com.orgask.orchestration.charters;

import com.orgask.graph.BindingKind;
import java.util.List;
import java.util.Objects;

/**
 * A position whose charter is reviewed, with everything below it. Titles are unique in an org.
 *
 * @param charter what routers and agents read
 * @param held    whether a person holds it
 */
public record Position(String title, String charter, BindingKind answeredBy, boolean held, List<Position> reports) {

    public Position {
        Objects.requireNonNull(title, "title");
        Objects.requireNonNull(charter, "charter");
        Objects.requireNonNull(answeredBy, "answeredBy");
        reports = List.copyOf(reports);
    }

    /** Whether an agent answers here, alone or as a draft for the holder. */
    boolean hasAgent() {
        return answeredBy == BindingKind.AGENT || answeredBy == BindingKind.HYBRID;
    }
}
