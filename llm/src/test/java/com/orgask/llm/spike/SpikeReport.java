package com.orgask.llm.spike;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * The only way the spike tests print anything. Lines are prefixed with {@code MCP spike} so they can be grepped, and
 * every line is checked against the secrets in play first: if a secret would be printed, nothing is printed and the
 * test fails. Lines should hold names, counts and sizes only, never tool output or model text.
 */
final class SpikeReport {

    private final String section;
    private final List<String> secrets;
    private final List<String> lines = new ArrayList<>();

    SpikeReport(String section, String... secrets) {
        this.section = section;
        this.secrets = List.of(secrets).stream().filter(Objects::nonNull).filter(s -> !s.isBlank()).toList();
    }

    void line(String format, Object... args) {
        String line = format.formatted(args);
        for (String secret : secrets) {
            if (line.contains(secret)) {
                throw new AssertionError("a secret would have been printed in the spike report; nothing printed");
            }
        }
        lines.add(line);
    }

    /** Prints the collected lines. Call last, after every line passed the check. */
    void print() {
        lines.forEach(l -> System.out.println("MCP spike [" + section + "] " + l));
    }
}
