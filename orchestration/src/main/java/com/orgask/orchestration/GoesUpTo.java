package com.orgask.orchestration;

import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Predicate;

/**
 * Where a held answer goes once its reviewer releases it (ADR-0025 §8c): the positions it passes on the way up, the
 * person who asked, and who else can see it. The reviewer is releasing data read with their own access, so this is
 * what their decision depends on.
 *
 * @param positions titles from the reviewed node's parent up to the case's origin; one the reviewer may not see is
 *                  {@link #HIDDEN}, never its title. Empty when the question was asked at the reviewed node itself.
 * @param asker     the asker's display name
 */
public record GoesUpTo(List<String> positions, String asker, String note) {

    public static final String HIDDEN = "a position you can't see";

    static final String NOTE = "Whoever can view the case at its origin sees it too.";

    public GoesUpTo {
        positions = List.copyOf(positions);
        Objects.requireNonNull(asker, "asker");
        Objects.requireNonNull(note, "note");
    }

    /** A node on the way up. */
    public record Position(UUID nodeId, String title) {}

    /** @param canSee whether the reviewer may see a node's structure ({@code view_structure}) */
    public static GoesUpTo of(List<Position> path, String asker, Predicate<UUID> canSee) {
        return new GoesUpTo(path.stream().map(p -> canSee.test(p.nodeId()) ? p.title() : HIDDEN).toList(), asker, NOTE);
    }
}
