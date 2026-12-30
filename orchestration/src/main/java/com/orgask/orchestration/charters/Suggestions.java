package com.orgask.orchestration.charters;

import com.orgask.core.Charter;
import java.util.List;
import java.util.Optional;

/**
 * Changes for what a review found, each with its test (ADR-0029).
 *
 * @param together   how all of them do that aren't worse, if there are several
 * @param conflicting offered as well, but they change the same words as a better one
 * @param without    the findings that other words could fix, but for which there is no suggestion
 * @param withoutChange topics for which it's clear who answers, but for which there is no suggestion
 * @param notChecked what is missing from the tests, in words
 * @param used       what the review and the suggestions took
 */
public record Suggestions(List<Tried> tried, Optional<Together> together, List<Suggestion> conflicting,
        List<Integer> without, List<Settled> withoutChange, List<String> notChecked, Usage used) implements Step {

    /** @param moved questions that go to the topic's new owner now, as the suggestion says; they don't count */
    public record Tried(Suggestion suggestion, List<Change> changes, Comparison comparison, List<String> moved) {}

    /** @param suggestions the ones that were tested together */
    public record Together(List<Suggestion> suggestions, Comparison comparison) {}

    public record Settled(String topic, String owner) {}

    public record Change(String title, Charter before, Charter after) {}
}
