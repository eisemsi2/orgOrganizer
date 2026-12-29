package com.orgask.orchestration.charters;

import com.orgask.core.Charter;
import java.util.Optional;

/**
 * A few words out of one part of a charter, a few words into it, or both.
 *
 * @param remove what goes, word for word; empty to only add something
 * @param add    what comes in its place, or at the end if nothing goes
 */
public record Edit(String title, Part part, String remove, String add) {

    /** The parts that decide where questions go. What a position knows is never changed (ADR-0029). */
    public enum Part { ANSWERS, LEAVES_TO_OTHERS }

    /** @return empty if it doesn't fit: the words aren't there exactly once, or nothing would change or be left */
    Optional<Charter> applyTo(Charter charter) {
        String before = part == Part.ANSWERS ? charter.answers() : charter.leavesToOthers().orElse("");
        String after = remove.isEmpty() ? added(before) : replaced(before);
        if (after == null || after.equals(before) || part == Part.ANSWERS && after.isEmpty()) {
            return Optional.empty();
        }
        return Optional.of(part == Part.ANSWERS ? new Charter(after, charter.leavesToOthers(), charter.knows())
                : new Charter(charter.answers(), Optional.of(after).filter(text -> !text.isEmpty()), charter.knows()));
    }

    /** A list goes on with a comma, a text with a new sentence. */
    private String added(String before) {
        return add.isEmpty() || before.isEmpty() ? before + add : before + (before.matches("(?s).*[.!?:;,]") ? " " : ", ") + add;
    }

    private String replaced(String before) {
        int at = before.indexOf(remove);
        int end = at + remove.length();
        if (at < 0 || before.indexOf(remove, at + 1) >= 0 || insideAWord(before, at) || insideAWord(before, end)) {
            return null;
        }
        String left = before.substring(0, at);
        String right = before.substring(end);
        return add.isEmpty() ? joined(left, right) : (left + add + right).strip();
    }

    private static boolean insideAWord(String text, int at) {
        return at > 0 && at < text.length() && Character.isLetterOrDigit(text.charAt(at - 1))
                && Character.isLetterOrDigit(text.charAt(at));
    }

    /** Without the comma and the space that belonged to what was taken out. */
    private static String joined(String left, String right) {
        String before = left.replaceAll("[ \t]+$", "");
        String after = right.replaceAll("^[ \t]+", "");
        if (after.startsWith(",") && (before.isEmpty() || before.endsWith(",") || before.endsWith("\n"))) {
            after = after.substring(1).replaceAll("^[ \t]+", "");
        }
        if (before.endsWith(",") && (after.isEmpty() || after.matches("(?s)[.;\n].*"))) {
            before = before.substring(0, before.length() - 1);
        }
        boolean space = !before.isEmpty() && !before.endsWith("\n") && !after.isEmpty() && !after.matches("(?s)[,.;:!?\n].*");
        return (before + (space ? " " : "") + after).strip();
    }
}
