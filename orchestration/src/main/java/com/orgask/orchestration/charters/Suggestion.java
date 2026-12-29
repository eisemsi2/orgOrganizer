package com.orgask.orchestration.charters;

import com.orgask.core.Charter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Who should answer a topic, and the words that make it so.
 *
 * @param finding the number of the finding it's for, counted from 1 as in the review
 */
public record Suggestion(int finding, String topic, String owner, List<Edit> edits) {

    public Suggestion {
        edits = List.copyOf(edits);
    }

    /** @return the org with these edits, or empty if one of them doesn't fit */
    Optional<Position> applyTo(Position top) {
        return apply(top, List.of(this));
    }

    /** An edit that several of them have counts once. */
    static Optional<Position> apply(Position top, List<Suggestion> suggestions) {
        Map<String, List<Edit>> edits = suggestions.stream().flatMap(suggestion -> suggestion.edits().stream())
                .collect(Collectors.groupingBy(Edit::title));
        Map<String, Charter> changed = new HashMap<>();
        for (Map.Entry<String, List<Edit>> some : edits.entrySet()) {
            Optional<Charter> after = charter(top, some.getKey()).flatMap(charter -> Edit.apply(charter, some.getValue()));
            if (after.isEmpty()) {
                return Optional.empty();
            }
            changed.put(some.getKey(), after.get());
        }
        return Optional.of(top.withCharters(changed));
    }

    /** Without those that don't fit together with the ones before them. */
    public static List<Suggestion> fitting(Position top, List<Suggestion> suggestions) {
        List<Suggestion> fitting = new ArrayList<>();
        for (Suggestion suggestion : suggestions) {
            fitting.add(suggestion);
            if (apply(top, fitting).isEmpty()) {
                fitting.removeLast();
            }
        }
        return fitting;
    }

    /**
     * The charters that change when all of these are applied.
     *
     * @return empty if one doesn't fit
     */
    public static Optional<Map<String, Charter>> charters(Position top, List<Suggestion> suggestions) {
        return apply(top, suggestions).map(changed -> suggestions.stream().flatMap(suggestion -> suggestion.titles().stream()).distinct()
                .collect(Collectors.toMap(title -> title, title -> charter(changed, title).orElseThrow())));
    }

    Set<String> titles() {
        return edits.stream().map(Edit::title).collect(Collectors.toSet());
    }

    private static Optional<Charter> charter(Position at, String title) {
        return at.title().equals(title) ? Optional.of(at.charter())
                : at.reports().stream().map(report -> charter(report, title)).flatMap(Optional::stream).findFirst();
    }
}
