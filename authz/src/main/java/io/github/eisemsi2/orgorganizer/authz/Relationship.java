package io.github.eisemsi2.orgorganizer.authz;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Objects;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * A relationship {@code resource#relation@subject}, optionally expiring.
 *
 * <p>Expiration is truncated to whole seconds so values round-trip identically between Postgres
 * (microseconds) and SpiceDB, and the outbox relay doesn't rewrite unchanged relationships.
 */
public record Relationship(ObjectRef resource, String relation, SubjectRef subject, Instant expiresAt) {

    private static final Pattern ZED = Pattern.compile(
            "([a-z][a-z0-9_]*):([^#]+)#([a-z][a-z0-9_]*)@([a-z][a-z0-9_]*):([^#\\[]+)(?:#([a-z][a-z0-9_]*))?"
                    + "(?:\\[expiration:([^\\]]+)])?");

    public Relationship {
        Objects.requireNonNull(resource, "resource");
        Objects.requireNonNull(relation, "relation");
        Objects.requireNonNull(subject, "subject");
        if (!ObjectRef.TYPE.matcher(relation).matches()) {
            throw new IllegalArgumentException("invalid relation: " + relation);
        }
        expiresAt = expiresAt == null ? null : expiresAt.truncatedTo(ChronoUnit.SECONDS);
    }

    public static Relationship of(ObjectRef resource, String relation, SubjectRef subject) {
        return new Relationship(resource, relation, subject, null);
    }

    /** The relationship's identity: everything except the expiration. */
    public Relationship key() {
        return expiresAt == null ? this : new Relationship(resource, relation, subject, null);
    }

    /** Parses zed syntax, e.g. {@code node:n1#holder@user:u1[expiration:2030-01-01T00:00:00Z]}. */
    public static Relationship parse(String text) {
        Matcher m = ZED.matcher(text.strip());
        if (!m.matches()) {
            throw new IllegalArgumentException("not a relationship: " + text);
        }
        return new Relationship(
                new ObjectRef(m.group(1), m.group(2)),
                m.group(3),
                new SubjectRef(new ObjectRef(m.group(4), m.group(5)), m.group(6)),
                m.group(7) == null ? null : Instant.parse(m.group(7)));
    }

    @Override
    public String toString() {
        String text = resource + "#" + relation + "@" + subject;
        return expiresAt == null ? text : text + "[expiration:" + expiresAt + "]";
    }
}
