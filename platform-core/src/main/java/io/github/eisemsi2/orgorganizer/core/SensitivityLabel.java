package io.github.eisemsi2.orgorganizer.core;

import java.util.Collection;
import java.util.Locale;

/**
 * Sensitivity of a claim, from least to most restrictive. The order must match the
 * {@code label_rank()} SQL function (checked by an integration test in the persistence module).
 */
public enum SensitivityLabel {
    PUBLIC,
    INTERNAL,
    CONFIDENTIAL,
    RESTRICTED;

    public int rank() {
        return ordinal();
    }

    public boolean isAtLeast(SensitivityLabel other) {
        return compareTo(other) >= 0;
    }

    /** The most restrictive of the given labels; {@link #PUBLIC} for an empty collection. */
    public static SensitivityLabel strictest(Collection<SensitivityLabel> labels) {
        SensitivityLabel result = PUBLIC;
        for (SensitivityLabel label : labels) {
            if (label.compareTo(result) > 0) {
                result = label;
            }
        }
        return result;
    }

    public String dbValue() {
        return name().toLowerCase(Locale.ROOT);
    }

    public static SensitivityLabel fromDbValue(String value) {
        return valueOf(value.toUpperCase(Locale.ROOT));
    }
}
