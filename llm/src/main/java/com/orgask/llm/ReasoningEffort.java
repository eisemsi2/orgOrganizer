package com.orgask.llm;

import java.util.Locale;

/**
 * How much a reasoning model thinks before answering. Always sent explicitly, because some providers default to the
 * slowest setting (Meta: {@code max} on Muse Ember). Meta's models reject {@code none}, so it is not offered.
 */
public enum ReasoningEffort {
    MINIMAL,
    LOW,
    MEDIUM,
    HIGH,
    XHIGH,
    MAX;

    /** The value on the wire, e.g. {@code "low"}. */
    public String wireValue() {
        return name().toLowerCase(Locale.ROOT);
    }
}
