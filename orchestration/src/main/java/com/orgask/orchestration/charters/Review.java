package com.orgask.orchestration.charters;

import java.util.List;
import java.util.OptionalDouble;

/**
 * What a review found. The shares (0 to 1) are averages over the first two runs of every question.
 *
 * @param questions test questions behind the numbers, without those {@code setAside}
 * @param setAside  questions that need several positions, so that going to several is right
 * @param right     how often the right position was asked
 * @param only      how often nobody else was asked
 * @param hasAnswer how often an agent's charter contains the answer; empty without agents
 * @param notChecked what is missing from this review, in words
 */
public record Review(int questions, List<String> setAside, double right, double only, OptionalDouble hasAnswer,
        List<PositionResult> positions, List<Finding> findings, List<String> notChecked, Usage used) {

    /**
     * @param reached    how often the position's own questions reached it, or somebody below it
     * @param only       how often they reached nobody else
     * @param alsoWentTo who else got one of them in most runs
     */
    public record PositionResult(String title, int questions, double reached, double only, List<String> alsoWentTo) {}
}
