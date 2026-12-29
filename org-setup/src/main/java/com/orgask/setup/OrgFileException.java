package com.orgask.setup;

import java.util.Comparator;
import java.util.List;
import java.util.stream.Collectors;

/** An org file that can't be applied, with everything that is wrong with it. */
public final class OrgFileException extends RuntimeException {

    /** @param line where it is, or 0 if it isn't about one line */
    public record Mistake(int line, String text) {
        @Override
        public String toString() {
            return line == 0 ? text : "line " + line + ": " + text;
        }
    }

    private final transient List<Mistake> mistakes;

    public OrgFileException(List<Mistake> mistakes) {
        super(mistakes.stream().sorted(Comparator.comparingInt(Mistake::line)).map(Mistake::toString)
                .collect(Collectors.joining("\n")));
        this.mistakes = mistakes.stream().sorted(Comparator.comparingInt(Mistake::line)).toList();
    }

    public List<Mistake> mistakes() {
        return mistakes;
    }
}
