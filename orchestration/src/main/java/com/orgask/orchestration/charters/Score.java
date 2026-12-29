package com.orgask.orchestration.charters;

import java.util.Optional;

/**
 * How one test question did before and after a change, as shares of its runs (0 to 1).
 *
 * @param aboutTopic whether it's one of those that the change is meant for
 * @param right      it reached the position it's meant for
 * @param only       and nobody else
 * @param answered   that position's charter has the answer; empty unless an agent answers from it
 */
public record Score(String question, String owner, boolean aboutTopic, Pair right, Pair only, Optional<Pair> answered) {

    public record Pair(double before, double after) {}
}
