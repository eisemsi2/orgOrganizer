package com.orgask.setup;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * What the database holds of the things a file can say. Only the company's own org: never anything about private graphs,
 * whose existence nobody else may learn (ADR-0010).
 *
 * @param models the company's models; a file describes one, so more than one can't be compared
 */
record CurrentOrg(Optional<String> company, List<Person> people, List<Model> models, List<Position> positions) {

    static final CurrentOrg NONE = new CurrentOrg(Optional.empty(), List.of(), List.of(), List.of());

    record Person(UUID id, String name, String email, boolean admin, boolean active) {}

    record Model(UUID id, OrgFile.Model model) {}

    /**
     * An active position.
     *
     * @param parent     empty for the top one
     * @param holder     the holder's email
     * @param answeredBy as {@link OrgFile.AnsweredBy} says it, or a kind that a file can't express
     * @param charter    the summary of the newest version
     */
    record Position(UUID id, Optional<UUID> parent, String title, Optional<String> holder, String answeredBy,
            Optional<String> charter) {}
}
