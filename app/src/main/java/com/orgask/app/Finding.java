package com.orgask.app;

import java.util.Objects;

/**
 * One line of the setup check (ADR-0038).
 *
 * @param text continues the name of the item: "Database: can't be reached"
 * @param fix  what to do, or empty
 */
record Finding(Kind kind, String item, String text, String fix) {

    enum Kind {
        OK("ok"),
        /** Worth knowing, but meant to be like that. */
        NOTE("note"),
        WRONG("WRONG"),
        /** Nobody knows, because something else is missing. */
        UNKNOWN("?");

        private final String label;

        Kind(String label) {
            this.label = label;
        }
    }

    Finding {
        Objects.requireNonNull(kind, "kind");
        Objects.requireNonNull(item, "item");
        Objects.requireNonNull(text, "text");
        Objects.requireNonNull(fix, "fix");
    }

    static Finding ok(String item, String text) {
        return new Finding(Kind.OK, item, text, "");
    }

    static Finding note(String item, String text, String fix) {
        return new Finding(Kind.NOTE, item, text, fix);
    }

    static Finding wrong(String item, String text, String fix) {
        return new Finding(Kind.WRONG, item, text, fix);
    }

    static Finding unknown(String item, String text) {
        return new Finding(Kind.UNKNOWN, item, text, "");
    }

    String lines() {
        return "%-7s%-13s%s\n%s".formatted(kind.label, item, text, fix.isEmpty() ? "" : " ".repeat(20) + (kind == Kind.NOTE ? "To change it: " : "To fix it: ") + fix + "\n");
    }
}
