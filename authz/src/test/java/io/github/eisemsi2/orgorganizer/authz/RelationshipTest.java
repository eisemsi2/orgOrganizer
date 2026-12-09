package io.github.eisemsi2.orgorganizer.authz;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import org.junit.jupiter.api.Test;

class RelationshipTest {

    @Test
    void parsesAndPrintsZedSyntax() {
        for (String text : new String[] {
                "node:n1#holder@user:u1",
                "graph:g1#browser@tenant:t1#member",
                "node:n1#delegate@user:u2[expiration:2030-01-01T00:00:00Z]",
        }) {
            assertThat(Relationship.parse(text)).hasToString(text);
        }
    }

    @Test
    void truncatesExpirationToSeconds() {
        Relationship relationship = new Relationship(ObjectRef.of("node", "n1"), "delegate", SubjectRef.user("u1"),
                Instant.parse("2030-01-01T00:00:00.987654Z"));
        assertThat(relationship.expiresAt()).isEqualTo(Instant.parse("2030-01-01T00:00:00Z"));
    }

    @Test
    void keyIgnoresExpiration() {
        Relationship expiring = Relationship.parse("node:n1#delegate@user:u1[expiration:2030-01-01T00:00:00Z]");
        assertThat(expiring.key()).isEqualTo(Relationship.parse("node:n1#delegate@user:u1"));
    }

    @Test
    void rejectsInvalidIdentifiers() {
        assertThatThrownBy(() -> ObjectRef.of("Node", "n1")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> ObjectRef.of("node", "has space")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> Relationship.parse("not a relationship")).isInstanceOf(IllegalArgumentException.class);
    }
}
