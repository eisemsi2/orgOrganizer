package com.orgask.graph;

import java.util.Objects;

/** A node's charter as it's stored: it never changes, a new charter is a new version (ADR-0035). */
public record CharterVersion(int version, String summary) {

    public CharterVersion {
        Objects.requireNonNull(summary, "summary");
    }
}
