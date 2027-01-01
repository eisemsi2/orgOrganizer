package com.orgask.orchestration.charters;

import com.orgask.orchestration.charters.Score.Pair;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.Random;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.stream.Stream;

/**
 * Better, worse or can't tell (ADR-0029 §5, and for edits by hand ADR-0037 §5).
 *
 * @param lost    questions that don't reach their position any more
 * @param gone    questions whose answer is no longer in the charter
 * @param shakier other questions that got worse, which can be chance
 */
public record Comparison(Verdict verdict, List<Score> scores, List<String> lost, List<String> gone, List<String> shakier) {

    private static final int DRAWS = 4000;
    /** Worse if at most 2.5% of the draws say otherwise. */
    private static final int DOUBTS_ABOUT_WORSE = DRAWS / 40;
    /** Better if at most 0.5% do. Questions go back and forth by themselves, and with 2.5% that too often looked better. */
    private static final int DOUBTS_ABOUT_BETTER = DRAWS / 200;
    /** For an average. With fewer, one lucky or unlucky question decides. */
    private static final int FEWEST = 4;

    /**
     * Asks again about what looks lost before it counts: with two runs, chance alone does that often.
     *
     * @param reachedLater  whether the question reaches its position when it's asked more often
     * @param answeredLater whether the charter has the answer when that's asked more often
     * @param byHand        whether somebody edited the charters. Nobody knows what for, so it's only better if the questions go to nobody
     *                      else: one that now reaches its position and another one means two charters claim it. Or if an agent's
     *                      charter has more answers, because people add facts as well.
     */
    static Comparison of(List<Score> scores, Predicate<Score> reachedLater, Predicate<Score> answeredLater, boolean byHand) {
        List<Score> lost = scores.stream().filter(score -> looksLost(score.right())).filter(reachedLater.negate()).toList();
        List<Score> gone = scores.stream().filter(score -> score.answered().filter(Comparison::looksLost).isPresent())
                .filter(answeredLater.negate()).toList();
        List<Score> shakier = scores.stream().filter(score -> !lost.contains(score) && !gone.contains(score))
                .filter(score -> pairs(score).anyMatch(pair -> pair.after() < pair.before())).toList();
        List<Score> topic = scores.stream().filter(Score::aboutTopic).toList();
        boolean worse = !lost.isEmpty() || !gone.isEmpty() || changed(scores, Score::right) < 0 || changed(scores, Score::only) < 0
                || changedAnswers(scores) < 0;
        boolean better = changed(topic, Score::only) > 0 || (byHand ? changedAnswers(topic) : changed(topic, Score::right)) > 0;
        return new Comparison(worse ? Verdict.WORSE : better ? Verdict.BETTER : Verdict.CANNOT_TELL, List.copyOf(scores),
                questions(lost), questions(gone), questions(shakier));
    }

    /** With questions or runs missing, a loss may have been missed as well. So it isn't called better. */
    Comparison unfinished() {
        return verdict == Verdict.BETTER ? new Comparison(Verdict.CANNOT_TELL, scores, lost, gone, shakier) : this;
    }

    /** Whether there were any questions about its topic. */
    boolean tested() {
        return scores.stream().anyMatch(Score::aboutTopic);
    }

    /** Whether a person should get to pick it. "Can't tell" is no reason to add words that changed nothing. */
    boolean offered() {
        double gain = scores.stream().filter(Score::aboutTopic).mapToDouble(score -> score.right().after() - score.right().before()
                + score.only().after() - score.only().before()).sum();
        return verdict != Verdict.WORSE && gain > 0;
    }

    static boolean looksLost(Pair pair) {
        return pair.before() == 1 && pair.after() == 0;
    }

    private static Stream<Pair> pairs(Score score) {
        return Stream.of(Optional.of(score.right()), Optional.of(score.only()), score.answered()).flatMap(Optional::stream);
    }

    private static int changedAnswers(List<Score> scores) {
        return changed(scores.stream().filter(score -> score.answered().isPresent()).toList(), score -> score.answered().orElseThrow());
    }

    /** 1 or -1 if the questions improved or got worse on average, whichever of them you happen to ask; otherwise 0. */
    private static int changed(List<Score> scores, Function<Score, Pair> measure) {
        double[] changes = scores.stream().map(measure).mapToDouble(pair -> pair.after() - pair.before()).toArray();
        if (changes.length < FEWEST) {
            return 0;
        }
        Random pick = new Random(3);   // the same questions always get the same verdict
        double[] sums = new double[DRAWS];
        for (int draw = 0; draw < DRAWS; draw++) {
            for (int i = 0; i < changes.length; i++) {
                sums[draw] += changes[pick.nextInt(changes.length)];
            }
        }
        Arrays.sort(sums);
        return sums[DOUBTS_ABOUT_BETTER] > 0 ? 1 : sums[DRAWS - 1 - DOUBTS_ABOUT_WORSE] < 0 ? -1 : 0;
    }

    private static List<String> questions(List<Score> scores) {
        return scores.stream().map(Score::question).toList();
    }
}
