package com.orgask.graph;

import java.util.Locale;

/** Who or what fills a node. Mirrors {@code node_bindings.kind}. */
public enum BindingKind {
    HUMAN, AGENT, HYBRID, INTEGRATION, EXTERNAL_AGENT, VACANT;

    public static BindingKind fromDbValue(String value) {
        return valueOf(value.toUpperCase(Locale.ROOT));
    }
}
