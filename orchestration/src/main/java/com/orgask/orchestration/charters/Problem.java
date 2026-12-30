package com.orgask.orchestration.charters;

import java.util.List;
import java.util.Set;

/**
 * Something that a review found and that other words can fix.
 *
 * @param number    of the finding in the review
 * @param topic     what it's about if that is settled, together with the only one in {@code mayAnswer}; otherwise empty
 * @param mayAnswer who can become the owner
 * @param mayChange whose charters have to do with it
 */
public record Problem(int number, String what, String topic, List<String> mayAnswer, Set<String> mayChange, List<Line> questions) {

    /** Whether it's clear who answers. */
    boolean settled() {
        return !topic.isEmpty();
    }

    /** A test question that went wrong. */
    public record Line(String question, String meantFor, String wentTo) {}
}
