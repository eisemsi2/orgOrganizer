package com.orgask.orchestration.charters;

import com.orgask.core.Charter;
import com.orgask.graph.BindingKind;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * A position whose charter is reviewed, with everything below it. Titles are unique in an org.
 *
 * @param held    whether a person holds it
 */
public record Position(String title, Charter charter, BindingKind answeredBy, boolean held, List<Position> reports) {

    public Position {
        Objects.requireNonNull(title, "title");
        Objects.requireNonNull(charter, "charter");
        Objects.requireNonNull(answeredBy, "answeredBy");
        reports = List.copyOf(reports);
    }

    /** The same positions with other charters, by title. */
    Position withCharters(Map<String, Charter> charters) {
        return new Position(title, charters.getOrDefault(title, charter), answeredBy, held,
                reports.stream().map(report -> report.withCharters(charters)).toList());
    }

    /** People know more than their charter says. An agent at the bottom knows nothing else. */
    boolean answersFromCharter() {
        return hasAgent() && reports.isEmpty();
    }

    /** Whether an agent answers here, alone or as a draft for the holder. */
    boolean hasAgent() {
        return answeredBy == BindingKind.AGENT || answeredBy == BindingKind.HYBRID;
    }
}
