package com.orgask.orchestration.charters;

import java.util.List;

/**
 * How the charters that somebody edited by hand compare with the ones before (ADR-0037).
 *
 * @param titles     the edited positions, in the order of the org
 * @param moved      questions from an old charter that go to another position now, as the charters say; they count for that one
 * @param contested  questions about what was added that another charter still claims as well; they don't speak for the edit
 * @param notChecked what is missing from the test, in words
 * @param complete   whether every question and answer that the test needs is there
 */
public record Edits(List<String> titles, Comparison comparison, List<Moved> moved, List<Moved> contested, List<String> notChecked,
        boolean complete) {

    public boolean tested() {
        return !comparison.scores().isEmpty();
    }

    /** Whether the result can stay. With something missing, a loss may have been missed as well, but one that was found is one. */
    public boolean settled() {
        return tested() && (complete || comparison.verdict() == Verdict.WORSE);
    }

    public record Moved(String question, String to) {}
}
