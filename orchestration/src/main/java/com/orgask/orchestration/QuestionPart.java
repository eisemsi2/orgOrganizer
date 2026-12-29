package com.orgask.orchestration;

import java.lang.Character.UnicodeScript;
import java.util.Optional;
import java.util.Set;
import java.util.stream.IntStream;

/**
 * Finds a part of a question that a model says it copied (ADR-0024 §3a). The result is cut out of the question itself,
 * so nothing a model wrote can reach a reader.
 */
public final class QuestionPart {

    /** Scripts written without spaces: a part may begin or end anywhere in them. */
    private static final Set<UnicodeScript> UNSPACED = Set.of(UnicodeScript.HAN, UnicodeScript.HIRAGANA,
            UnicodeScript.KATAKANA, UnicodeScript.THAI, UnicodeScript.LAO, UnicodeScript.KHMER, UnicodeScript.MYANMAR);

    private QuestionPart() {}

    /**
     * The place in {@code question} that {@code part} copies, as written there; empty if it isn't a copy. Only letters
     * and digits are compared, ignoring case, and only whole words match.
     */
    public static Optional<String> copiedFrom(String question, String part) {
        int[] text = question.codePoints().toArray();
        int[] copy = part.codePoints().toArray();
        int[] textAt = wordCharacters(text);
        int[] copyAt = wordCharacters(copy);
        if (copyAt.length == 0) {
            return Optional.empty();
        }
        for (int first = 0; first + copyAt.length <= textAt.length; first++) {
            int start = textAt[first];
            int end = textAt[first + copyAt.length - 1] + 1;
            if (sameCharacters(text, textAt, first, copy, copyAt) && !insideWord(text, start) && !insideWord(text, end)) {
                // Symbols next to it belong to the part if the copy has them too: ".NET", "C++", a question mark.
                for (int i = copyAt[copyAt.length - 1] + 1; i < copy.length && end < text.length && text[end] == copy[i]; i++) {
                    end++;
                }
                for (int i = copyAt[0] - 1; i >= 0 && start > 0 && text[start - 1] == copy[i]; i--) {
                    start--;
                }
                return Optional.of(new String(text, start, end - start).strip());
            }
        }
        return Optional.empty();
    }

    private static boolean sameCharacters(int[] text, int[] textAt, int first, int[] copy, int[] copyAt) {
        return IntStream.range(0, copyAt.length).allMatch(i -> lower(text[textAt[first + i]]) == lower(copy[copyAt[i]]));
    }

    private static int lower(int character) {
        return Character.toLowerCase(Character.toUpperCase(character));
    }

    /** Whether a cut before {@code index} would split a word. */
    private static boolean insideWord(int[] text, int index) {
        return index > 0 && index < text.length && inWord(text[index - 1]) && inWord(text[index])
                && !UNSPACED.contains(UnicodeScript.of(text[index - 1])) && !UNSPACED.contains(UnicodeScript.of(text[index]));
    }

    private static int[] wordCharacters(int[] text) {
        return IntStream.range(0, text.length).filter(i -> inWord(text[i])).toArray();
    }

    /** Letters, digits and the marks that combine with them, as vowels do in Hindi and Thai. */
    private static boolean inWord(int character) {
        return switch (Character.getType(character)) {
            case Character.NON_SPACING_MARK, Character.COMBINING_SPACING_MARK, Character.ENCLOSING_MARK -> true;
            default -> Character.isLetterOrDigit(character);
        };
    }
}
