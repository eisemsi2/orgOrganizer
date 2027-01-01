package com.orgask.setup;

import com.orgask.core.Charter;
import java.time.OffsetDateTime;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.stream.Stream;

/**
 * What one run did to the charters of an org file (ADR-0034).
 *
 * @param at       when the run started
 * @param who      who ran the command, or nothing if that was erased; with {@link How#HAND} somebody else may have edited the file
 * @param why      what was decided, in words; nothing if that was erased
 * @param charters the ones that changed, as they are afterwards, or {@link #ERASED}; empty for a position that is gone
 * @param tests    what the run measured; may be empty
 */
public record CharterChange(int number, OffsetDateTime at, String who, How how, List<String> why, Map<String, Optional<Charter>> charters,
        List<Tests> tests) {

    public enum How { ASSISTANT, HAND, RESTORE }

    /** What the charter was before somebody erased it (ADR-0036). A change never has an empty charter otherwise. */
    public static final Charter ERASED = new Charter("", Optional.empty(), Optional.empty());

    public CharterChange {
        why = List.copyOf(why);
        charters = Collections.unmodifiableMap(new LinkedHashMap<>(charters));   // in the order of the org
        tests = List.copyOf(tests);
    }

    CharterChange and(Tests more) {
        return new CharterChange(number, at, who, how, why, charters, Stream.concat(tests.stream(), Stream.of(more)).toList());
    }

    /** Why it was made, and the topics that were tested for that. */
    List<String> reasons() {
        return Stream.concat(why.stream(), tests.stream().filter(Tests::ofATopic).map(Tests::about)).toList();
    }

    /** Without what says these words: a charter goes as a whole, and so do the reasons and the author. */
    CharterChange without(Words words) {
        Map<String, Optional<Charter>> others = new LinkedHashMap<>(charters);
        others.replaceAll((title, charter) -> charter.filter(words::in).isPresent() ? Optional.of(ERASED) : charter);
        return new CharterChange(number, at, words.in(who) ? "" : who, how, why.stream().anyMatch(words::in) ? List.of() : why, others,
                tests.stream().map(one -> one.without(words)).toList());
    }

    /**
     * Numbers from different tests can't be compared, because their questions differ.
     *
     * @param about    what was tested: {@link #REVIEW}, {@link #EARLIER_REVIEW}, {@link #editsSince}, or the topic of a suggestion, which can be
     *                 {@link #ERASED}
     * @param model    the one that chose whom to ask
     * @param right    how often the questions reached the right position
     * @param only     how often they reached nobody else
     * @param answered how often an agent's charter had the answer; empty without agents
     * @param verdict  better, worse or can't tell; empty if there was nothing to compare with
     */
    public record Tests(String about, String model, int questions, Share right, Share only, Optional<Share> answered, Optional<String> verdict) {

        /** Of the charters as they are after the change. */
        public static final String REVIEW = "review";
        /** The same run has changed charters after it, so it says nothing about how they are now. */
        public static final String EARLIER_REVIEW = "review before the last step";
        public static final String ERASED = "erased";
        private static final String EDITS = "edits by hand since change ";

        /** What was edited by hand after this change, and how it compares with the charters then (ADR-0037). */
        public static String editsSince(int number) {
            return EDITS + number;
        }

        Tests butChartersChangedLater() {
            return about.equals(REVIEW) ? about(EARLIER_REVIEW) : this;
        }

        private Tests without(Words words) {
            return ofATopic() && words.in(about) ? about(ERASED) : this;
        }

        private boolean ofATopic() {
            return !List.of(REVIEW, EARLIER_REVIEW).contains(about) && !about.matches(EDITS + "\\d+");
        }

        private Tests about(String other) {
            return new Tests(other, model, questions, right, only, answered, verdict);
        }
    }

    /** @param before with the old charters and the same questions; empty for first charters */
    public record Share(OptionalDouble before, double after) {}
}
