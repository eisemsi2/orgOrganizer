package com.orgask.orchestration.charters;

import com.orgask.core.Charter;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * Charters made from what a person said (ADR-0030), before anybody agreed to them.
 *
 * @param changes  every charter that is new or different, in the order of the org
 * @param leftOut  what they said that is in no part of the charter
 * @param asSaid   the positions whose line became the charter as it is, because the model gave nothing usable
 * @param without  the positions that still have no charter
 * @param blocked  topics that don't get to a position, because a manager above leaves them to others
 */
public record Draft(List<Suggestions.Change> changes, List<LeftOut> leftOut, List<String> asSaid, List<String> without,
        List<Blocked> blocked, Usage used) {

    public record LeftOut(String title, List<String> words) {}

    public record Blocked(String manager, String topic, String owner) {}

    /** What to write into the org file, by title. */
    public Map<String, Charter> charters() {
        return changes.stream().collect(Collectors.toMap(Suggestions.Change::title, Suggestions.Change::after));
    }
}
