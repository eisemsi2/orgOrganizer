package io.github.eisemsi2.orgorganizer.authz.sync;

import io.github.eisemsi2.orgorganizer.authz.Relationship;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Difference between desired and current relationships.
 *
 * <p>{@code touch}: desired relationships that are missing, or present with a different expiration.
 * {@code delete}: current relationships that are no longer desired.
 */
public record RelationshipDiff(List<Relationship> touch, List<Relationship> delete) {

    public RelationshipDiff {
        touch = List.copyOf(touch);
        delete = List.copyOf(delete);
    }

    public static RelationshipDiff between(Collection<Relationship> desired, Collection<Relationship> current) {
        Map<Relationship, Relationship> currentByKey = byKey(current);
        Map<Relationship, Relationship> desiredByKey = byKey(desired);

        List<Relationship> touch = new ArrayList<>();
        desiredByKey.forEach((key, wanted) -> {
            Relationship existing = currentByKey.get(key);
            if (existing == null || !Objects.equals(existing.expiresAt(), wanted.expiresAt())) {
                touch.add(wanted);
            }
        });

        List<Relationship> delete = new ArrayList<>();
        currentByKey.forEach((key, existing) -> {
            if (!desiredByKey.containsKey(key)) {
                delete.add(existing.key());
            }
        });
        return new RelationshipDiff(touch, delete);
    }

    public boolean isEmpty() {
        return touch.isEmpty() && delete.isEmpty();
    }

    private static Map<Relationship, Relationship> byKey(Collection<Relationship> relationships) {
        Map<Relationship, Relationship> result = new LinkedHashMap<>();
        for (Relationship relationship : relationships) {
            result.put(relationship.key(), relationship);
        }
        return result;
    }
}
