package io.github.eisemsi2.orgorganizer.authz;

import java.util.List;

/** Permission checks. The only authorization interface request-handling code should use. */
public interface Authorizer {

    /** Whether {@code subject} has {@code permission} on {@code resource}. */
    boolean check(ObjectRef resource, String permission, SubjectRef subject, Consistency consistency);

    /** Ids of all objects of {@code resourceType} on which {@code subject} has {@code permission}. */
    List<String> lookupResources(String resourceType, String permission, SubjectRef subject, Consistency consistency);
}
