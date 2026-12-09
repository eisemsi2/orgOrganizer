package io.github.eisemsi2.orgorganizer.authz.sync;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.eisemsi2.orgorganizer.authz.Relationship;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

class RelationshipDiffTest {

    private static List<Relationship> rels(String... text) {
        return Stream.of(text).map(Relationship::parse).toList();
    }

    @Test
    void identicalSetsProduceNoChanges() {
        List<Relationship> same = rels("node:n1#parent@node:n0", "node:n1#holder@user:u1");
        assertThat(RelationshipDiff.between(same, same).isEmpty()).isTrue();
    }

    @Test
    void touchesMissingAndDeletesExtra() {
        RelationshipDiff diff = RelationshipDiff.between(
                rels("node:n1#parent@node:n2", "node:n1#holder@user:u1"),
                rels("node:n1#parent@node:n0", "node:n1#holder@user:u1"));
        assertThat(diff.touch()).containsExactlyElementsOf(rels("node:n1#parent@node:n2"));
        assertThat(diff.delete()).containsExactlyElementsOf(rels("node:n1#parent@node:n0"));
    }

    @Test
    void changedExpirationIsATouchNotADelete() {
        RelationshipDiff diff = RelationshipDiff.between(
                rels("node:n1#delegate@user:u2[expiration:2031-01-01T00:00:00Z]"),
                rels("node:n1#delegate@user:u2[expiration:2030-01-01T00:00:00Z]"));
        assertThat(diff.touch()).containsExactlyElementsOf(rels("node:n1#delegate@user:u2[expiration:2031-01-01T00:00:00Z]"));
        assertThat(diff.delete()).isEmpty();
    }

    @Test
    void removingExpirationIsATouch() {
        RelationshipDiff diff = RelationshipDiff.between(
                rels("graph:g1#member@user:u1"),
                rels("graph:g1#member@user:u1[expiration:2030-01-01T00:00:00Z]"));
        assertThat(diff.touch()).containsExactlyElementsOf(rels("graph:g1#member@user:u1"));
        assertThat(diff.delete()).isEmpty();
    }

    @Test
    void deletedObjectRemovesEverything() {
        RelationshipDiff diff = RelationshipDiff.between(List.of(),
                rels("node:n1#graph@graph:g1", "node:n1#delegate@user:u2[expiration:2030-01-01T00:00:00Z]"));
        assertThat(diff.touch()).isEmpty();
        assertThat(diff.delete()).containsExactlyElementsOf(rels("node:n1#graph@graph:g1", "node:n1#delegate@user:u2"));
    }
}
