package com.orgask.app;

import com.orgask.orchestration.charters.Comparison;
import com.orgask.orchestration.charters.Review;
import com.orgask.orchestration.charters.Score;
import com.orgask.orchestration.charters.Score.Pair;
import com.orgask.setup.CharterChange.Share;
import com.orgask.setup.CharterChange.Tests;
import java.util.List;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.function.Function;

/** The numbers of a review or a comparison, as the history keeps them (ADR-0034). */
final class Measured {

    private Measured() {}

    /** Empty if there was no question to count. */
    static Optional<Tests> of(Review review, String model) {
        return review.questions() == 0 ? Optional.empty() : Optional.of(new Tests(Tests.REVIEW, model, review.questions(), alone(review.right()), alone(review.only()),
                review.hasAnswer().isPresent() ? Optional.of(alone(review.hasAnswer().getAsDouble())) : Optional.empty(), Optional.empty()));
    }

    static Tests of(String about, Comparison comparison, String model) {
        List<Score> scores = comparison.scores();
        List<Score> ofAgents = scores.stream().filter(score -> score.answered().isPresent()).toList();
        return new Tests(about, model, scores.size(), average(scores, Score::right), average(scores, Score::only),
                ofAgents.isEmpty() ? Optional.empty() : Optional.of(average(ofAgents, score -> score.answered().orElseThrow())),
                Optional.of(switch (comparison.verdict()) {
                    case BETTER -> "better";
                    case CANNOT_TELL -> "can't tell";
                    case WORSE -> "worse";
                }));
    }

    private static Share alone(double share) {
        return new Share(OptionalDouble.empty(), rounded(share));
    }

    private static Share average(List<Score> scores, Function<Score, Pair> value) {
        return new Share(OptionalDouble.of(rounded(scores.stream().map(value).mapToDouble(Pair::before).average().orElse(0))),
                rounded(scores.stream().map(value).mapToDouble(Pair::after).average().orElse(0)));
    }

    /** 0.6667 is precise enough, and a person may read the file. */
    private static double rounded(double share) {
        return Math.round(share * 10_000) / 10_000.0;
    }
}
