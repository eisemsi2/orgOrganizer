package com.orgask.setup;

import com.orgask.core.Charter;
import java.text.Normalizer;
import java.util.List;
import java.util.Optional;
import java.util.regex.MatchResult;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Words that have to be erased, for example a phone number (ADR-0036). Capital letters, line breaks and the number of spaces don't
 * matter, because nobody remembers those. They only count as whole words: who erases Ida doesn't mean Friday.
 */
public final class Words {

    private static final String REST_OF_A_WORD = "([\\p{L}\\p{N}]*)";
    /** How many characters a quote shows before and after the words. */
    private static final int AROUND = 30;

    private final Pattern pattern;

    /** @throws IllegalArgumentException if there are none: everything would say that */
    public Words(String text) {
        String words = plain(text);
        if (words.isEmpty()) {
            throw new IllegalArgumentException("no words");
        }
        this.pattern = Pattern.compile((Character.isLetterOrDigit(words.codePointAt(0)) ? REST_OF_A_WORD : "()") + Pattern.quote(words)
                + (Character.isLetterOrDigit(words.codePointBefore(words.length())) ? REST_OF_A_WORD : "()"), Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    }

    boolean in(String text) {
        return found(text).anyMatch(Words::whole);
    }

    boolean in(Charter charter) {
        return parts(charter).anyMatch(this::in);
    }

    /** Words that only have these inside, such as Friday for Ida. */
    Stream<String> inside(String text) {
        return found(text).filter(match -> !whole(match)).map(MatchResult::group).distinct();
    }

    Stream<String> inside(Charter charter) {
        return parts(charter).flatMap(this::inside);
    }

    /** @param texts at least one of them says the words; the first one that does is quoted, on one line */
    String quote(List<String> texts) {
        String text = plain(texts.stream().filter(this::in).findFirst().orElseThrow());
        MatchResult match = found(text).filter(Words::whole).findFirst().orElseThrow();
        int from = match.start() <= AROUND ? 0 : text.indexOf(' ', match.start() - AROUND - 1) + 1;
        int to = text.length() - match.end() <= AROUND ? text.length() : text.lastIndexOf(' ', match.end() + AROUND);
        from = from == 0 && match.start() > AROUND || from > match.start() ? match.start() : from;
        to = Math.max(to, match.end());
        return (from > 0 ? "… " : "") + text.substring(from, to) + (to < text.length() ? " …" : "");
    }

    String quote(Charter charter) {
        return quote(parts(charter).toList());
    }

    private Stream<MatchResult> found(String text) {
        return pattern.matcher(plain(text)).results();
    }

    private static boolean whole(MatchResult match) {
        return match.group(1).isEmpty() && match.group(2).isEmpty();
    }

    private static Stream<String> parts(Charter charter) {
        return Stream.concat(Stream.of(charter.answers()), Stream.of(charter.leavesToOthers(), charter.knows()).flatMap(Optional::stream));
    }

    private static String plain(String text) {
        return Normalizer.normalize(text, Normalizer.Form.NFKC).replaceAll("\\s+", " ").strip();
    }
}
