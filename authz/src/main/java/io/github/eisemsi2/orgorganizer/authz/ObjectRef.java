package io.github.eisemsi2.orgorganizer.authz;

import java.util.Objects;
import java.util.regex.Pattern;

/** A SpiceDB object, e.g. {@code node:6f1c...}. */
public record ObjectRef(String type, String id) {

    static final Pattern TYPE = Pattern.compile("[a-z][a-z0-9_]{1,62}[a-z0-9]");
    static final Pattern ID = Pattern.compile("[a-zA-Z0-9/_|\\-=+]{1,1024}");

    public ObjectRef {
        Objects.requireNonNull(type, "type");
        Objects.requireNonNull(id, "id");
        if (!TYPE.matcher(type).matches()) {
            throw new IllegalArgumentException("invalid object type: " + type);
        }
        if (!ID.matcher(id).matches()) {
            throw new IllegalArgumentException("invalid object id: " + id);
        }
    }

    public static ObjectRef of(String type, Object id) {
        return new ObjectRef(type, id.toString());
    }

    @Override
    public String toString() {
        return type + ":" + id;
    }
}
