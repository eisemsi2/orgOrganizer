package com.orgask.setup;

import com.orgask.core.Charter;
import java.time.OffsetDateTime;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalDouble;

/**
 * What one run did to the charters of an org file (ADR-0034).
 *
 * @param at       when the run started
 * @param who      who ran the command; with {@link How#HAND} somebody else may have edited the file
 * @param why      what was decided, in words
 * @param charters the ones that changed, as they are afterwards; empty for a position that is gone
 * @param tests    what the run measured; may be empty
 */
public record CharterChange(int number, OffsetDateTime at, String who, How how, List<String> why, Map<String, Optional<Charter>> charters,
        List<Tests> tests) {

    public enum How { ASSISTANT, HAND, RESTORE }

    public CharterChange {
        why = List.copyOf(why);
        charters = Collections.unmodifiableMap(new LinkedHashMap<>(charters));   // in the order of the org
        tests = List.copyOf(tests);
    }

    /**
     * Numbers from different tests can't be compared, because their questions differ.
     *
     * @param about    what was tested: "review", or the topic of an edit
     * @param model    the one that chose whom to ask
     * @param right    how often the questions reached the right position
     * @param only     how often they reached nobody else
     * @param answered how often an agent's charter had the answer; empty without agents
     * @param verdict  better, worse or can't tell; empty if there was nothing to compare with
     */
    public record Tests(String about, String model, int questions, Share right, Share only, Optional<Share> answered, Optional<String> verdict) {}

    /** @param before with the old charters and the same questions; empty for first charters */
    public record Share(OptionalDouble before, double after) {}
}
