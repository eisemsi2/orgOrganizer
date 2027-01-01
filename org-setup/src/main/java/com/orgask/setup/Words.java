package com.orgask.setup;

import com.orgask.core.Charter;
import java.text.Normalizer;
import java.util.Locale;
import java.util.Optional;
import java.util.stream.Stream;

/**
 * Words that have to be erased, for example a phone number (ADR-0036). Capital letters, line breaks and the number of spaces don't
 * matter, because nobody remembers those.
 */
public record Words(String text) {

    /** @throws IllegalArgumentException if there are none: everything would say that */
    public Words {
        text = plain(text);
        if (text.isEmpty()) {
            throw new IllegalArgumentException("no words");
        }
    }

    boolean in(String other) {
        return plain(other).contains(text);
    }

    boolean in(Charter charter) {
        return Stream.concat(Stream.of(charter.answers()), Stream.of(charter.leavesToOthers(), charter.knows()).flatMap(Optional::stream)).anyMatch(this::in);
    }

    private static String plain(String text) {
        return Normalizer.normalize(text, Normalizer.Form.NFKC).replaceAll("(?U)\\s+", " ").strip().toLowerCase(Locale.ROOT);
    }
}
