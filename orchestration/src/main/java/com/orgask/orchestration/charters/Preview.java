package com.orgask.orchestration.charters;

import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Where one question would go (FR-B11).
 *
 * @param runs       how often it was followed
 * @param stops      everybody it was passed to in some run, in the order of the org
 * @param outcomes   who would be asked to answer, the most frequent first
 * @param notAsked   parts of the question that nobody would get, and in how many runs; blank if the router couldn't quote it
 */
public record Preview(String question, int runs, List<Stop> stops, List<Outcome> outcomes, Map<String, Integer> notAsked,
        Usage used) {

    /** What happens at a position, apart from passing the question on. */
    public enum Does { AGENT_ANSWERS, AGENT_DRAFTS, HOLDER_IS_ASKED, NOBODY_THERE, TURNS_IT_DOWN }

    /**
     * @param level  0 at the top
     * @param seen   in how many runs the question got here
     * @param does   what happened then, and how often; the rest was only passed on
     * @param reason the router's, when it went the most frequent way
     */
    public record Stop(String title, int level, int seen, Map<Does, Integer> does, Optional<String> reason) {}

    /** @param asked empty if nobody would be */
    public record Outcome(List<String> asked, int times) {}
}
