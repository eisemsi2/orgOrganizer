package com.orgask.orchestration.charters;

import java.util.List;
import java.util.Map;

/** Something about the charters that a person should look at. Positions are named by title. */
public sealed interface Finding {

    /** Questions written for one of these positions went to all the others in most runs. */
    record Overlap(List<String> titles, List<Shared> questions) implements Finding {}

    /**
     * @param instead whether {@code owner}, for whom it was written, didn't get it in most runs
     * @param wentTo  who else got it, and how often
     */
    record Shared(String question, String owner, boolean instead, Map<String, Integer> wentTo, int runs) {}

    /** The charter of {@code title} doesn't name topics that it, or a position below it, answers. */
    record Unnamed(String title, List<Missed> questions) implements Finding {}

    /** @param times how often the question didn't reach {@code owner} */
    record Missed(String question, String owner, int times, int runs) {}

    /** {@code manager} answers what a position below should: {@code times} says how often it stayed there. */
    record KeptByManager(String manager, List<Missed> questions) implements Finding {}

    /** Nobody holds these positions and no agent answers there, so whoever asks gets no answer. Not about the charters. */
    record Vacant(List<String> titles) implements Finding {}

    /** The charter names nothing that somebody could ask about. */
    record TooThin(String title) implements Finding {}

    /** The question reaches the agent, but its charter doesn't contain the answer. */
    record AgentCannotAnswer(String title, List<String> questions) implements Finding {}

    /** Two charters say something that can't both be true. */
    record DifferentFacts(String one, String quoteOne, String other, String quoteOther) implements Finding {}

    /** Questions asked at the top are never passed on this far. */
    record TooDeep(List<String> titles, int limit) implements Finding {}
}
