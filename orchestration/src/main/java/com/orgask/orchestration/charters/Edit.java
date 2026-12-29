package com.orgask.orchestration.charters;

import com.orgask.core.Charter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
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

    /** The words come without the commas around them, unless those go as well. A model often adds its own. */
    public Edit {
        add = remove.startsWith(",") ? add : add.replaceFirst("^[\\s,]+", "");
        add = remove.stripTrailing().endsWith(",") ? add : add.replaceFirst("[\\s,]+$", "");
    }

    /** Where in the original text an edit takes something out. */
    private record Cut(int from, int to, String add) {}

    /**
     * All edits of one charter at once. Each refers to the text as it was, not to what another one made of it.
     *
     * @return empty if they don't fit: words aren't there exactly once, two edits change the same words, or nothing would
     *         change or be left
     */
    static Optional<Charter> apply(Charter charter, List<Edit> edits) {
        String leaves = charter.leavesToOthers().orElse("");
        String answersAfter = change(charter.answers(), of(edits, Part.ANSWERS));
        String leavesAfter = change(leaves, of(edits, Part.LEAVES_TO_OTHERS));
        if (answersAfter == null || leavesAfter == null || answersAfter.isEmpty()
                || answersAfter.equals(charter.answers()) && leavesAfter.equals(leaves)) {
            return Optional.empty();
        }
        return Optional.of(new Charter(answersAfter, Optional.of(leavesAfter).filter(text -> !text.isEmpty()), charter.knows()));
    }

    private static List<Edit> of(List<Edit> edits, Part part) {
        return edits.stream().filter(edit -> edit.part() == part).distinct().toList();
    }

    /** @return null if they don't fit */
    private static String change(String before, List<Edit> edits) {
        List<Cut> cuts = new ArrayList<>();
        for (Edit edit : edits) {
            if (!edit.remove().isEmpty()) {
                int from = before.indexOf(edit.remove());
                int to = from + edit.remove().length();
                if (from < 0 || before.indexOf(edit.remove(), from + 1) >= 0 || insideAWord(before, from) || insideAWord(before, to)) {
                    return null;
                }
                cuts.add(new Cut(from, to, edit.add()));
            }
        }
        cuts.sort(Comparator.comparingInt(Cut::from).reversed());   // from the end, so that the places before stay right
        String text = before;
        int next = before.length();
        for (Cut cut : cuts) {
            if (cut.to() > next) {
                return null;
            }
            next = cut.from();
            String left = text.substring(0, cut.from());
            String right = text.substring(Math.min(cut.to(), text.length()));   // a comma behind it may be gone already
            text = cut.add().isEmpty() ? joined(left, right) : left + cut.add() + right;
        }
        text = text.strip();
        for (Edit edit : edits) {
            if (edit.remove().isEmpty()) {
                text = added(text, edit.add());
            }
        }
        return text;
    }

    /** A list goes on with a comma, a text with a new sentence. */
    private static String added(String before, String add) {
        return add.isEmpty() || before.isEmpty() ? before + add : before + (before.matches("(?s).*[.!?:;,]") ? " " : ", ") + add;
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
        return before + (space ? " " : "") + after;
    }
}
