package com.orgask.orchestration.charters;

import com.orgask.core.Charter;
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
        Map<String, Charter> changed = new HashMap<>();
        for (Edit edit : edits) {
            Optional<Charter> after = charter(top, edit.title())
                    .flatMap(charter -> edit.applyTo(changed.getOrDefault(edit.title(), charter)));
            if (after.isEmpty()) {
                return Optional.empty();
            }
            changed.put(edit.title(), after.get());
        }
        return Optional.of(top.withCharters(changed));
    }

    Set<String> titles() {
        return edits.stream().map(Edit::title).collect(Collectors.toSet());
    }

    private static Optional<Charter> charter(Position at, String title) {
        return at.title().equals(title) ? Optional.of(at.charter())
                : at.reports().stream().map(report -> charter(report, title)).flatMap(Optional::stream).findFirst();
    }
}
