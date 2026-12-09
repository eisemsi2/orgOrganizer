package io.github.eisemsi2.orgorganizer.authz;

import java.util.Objects;

/**
 * The subject of a relationship or check: an object, optionally narrowed to a relation of it
 * (a "subject set", e.g. {@code tenant:acme#member}).
 */
public record SubjectRef(ObjectRef object, String relation) {

    public SubjectRef {
        Objects.requireNonNull(object, "object");
        if (relation != null && !ObjectRef.TYPE.matcher(relation).matches()) {
            throw new IllegalArgumentException("invalid subject relation: " + relation);
        }
    }

    public static SubjectRef of(String type, Object id) {
        return new SubjectRef(ObjectRef.of(type, id), null);
    }

    public static SubjectRef user(Object id) {
        return of("user", id);
    }

    public static SubjectRef node(Object id) {
        return of("node", id);
    }

    @Override
    public String toString() {
        return relation == null ? object.toString() : object + "#" + relation;
    }
}
