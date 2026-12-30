package com.orgask.orchestration.charters;

import com.orgask.orchestration.charters.Undecided.Candidate;
import com.orgask.orchestration.charters.Undecided.Decision;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

/** A decision in words, for the person who makes it. */
public final class DecisionText {

    private DecisionText() {}

    /** @param number which one of {@code all} it is */
    public static String of(Decision decision, int number, int all) {
        int width = decision.candidates().stream().mapToInt(candidate -> candidate.title().length()).max().orElse(0);
        return "%d of %d. Who should answer questions about %s?\n\n".formatted(number, all, decision.topic())
                + decision.questions().stream().map(line -> "     \"%s\"\n        went to %s\n".formatted(line.question(), line.wentTo()))
                        .collect(Collectors.joining())
                + "\n" + IntStream.range(0, decision.candidates().size()).mapToObj(i -> option(i + 1, decision.candidates().get(i), width))
                        .collect(Collectors.joining("\n"));
    }

    private static String option(int number, Candidate candidate, int width) {
        return ("  %2d  %-" + width + "s  %s").formatted(number, candidate.title(), candidate.words().isEmpty()
                ? "its charter doesn't name this" : "its charter says \"" + candidate.words() + "\"");
    }
}
