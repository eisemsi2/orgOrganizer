package com.orgask.orchestration.charters;

import java.util.List;

/**
 * A review that found topics for which somebody has to decide who answers (ADR-0032). It has everything that's needed to go on
 * later, in another process.
 *
 * @param decisions what a person decides, the ones with the most questions first
 * @param more      how many decisions are left for another run
 * @param others    the problems that need no decision
 * @param questions all questions of the review: they test the changes
 * @param used      what the review took, with the test of edits by hand
 * @param forEdits  how many of these calls were for that test
 */
public record Undecided(List<Decision> decisions, int more, List<Problem> others, List<Question> questions, Usage used, int forEdits) implements Step {

    /**
     * @param finding    the number of the finding in the review
     * @param candidates the positions that got these questions, in the order of the org
     * @param anyoneElse who else could answer
     */
    public record Decision(int finding, String topic, List<Candidate> candidates, List<String> anyoneElse, List<Problem.Line> questions) {}

    /** @param words how the charter names the topic, or empty if it doesn't */
    public record Candidate(String title, String words) {}

    public record Question(String text, String owner) {}
}
