package com.orgask.orchestration.charters;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/** Asks the same questions before and after a change of charters, and says how they did (ADR-0029 §4 and 5). */
final class BeforeAfter {

    /** What looks lost is asked this much more often before it counts. */
    static final int AGAIN = 5;

    private static final int RUNS = CharterReview.RUNS;

    private final Work work;
    private final boolean byHand;

    /** @param byHand whether somebody edited the charters, see {@link Comparison#of} */
    BeforeAfter(Work work, boolean byHand) {
        this.work = work;
        this.byHand = byHand;
    }

    /**
     * One question before and after a change.
     *
     * @param topic         whether it was written for what the change is about
     * @param answered      whose charter had to have the answer before the change
     * @param answersBefore whether that charter has it, asked again and again
     * @param answersAfter  the same for the charter of whoever should get it after the change
     */
    record Case(Asked before, Asked after, boolean topic, Position answered, List<Boolean> answersBefore, List<Boolean> answersAfter) {

        Case(Asked before, Asked after, boolean topic) {
            this(before, after, topic, before.owner(), new ArrayList<>(), new ArrayList<>());
        }

        /**
         * The same question for another owner, before and after. If an agent answered it until now, its facts have to be there for the new
         * owner, too.
         */
        Case now(Position ownerBefore, Position ownerAfter) {
            return new Case(new Asked(before.question(), ownerBefore, before.byRun()), new Asked(after.question(), ownerAfter, after.byRun()), topic,
                    answered.answersFromCharter() ? answered : ownerBefore, new ArrayList<>(), new ArrayList<>());
        }

        /** Whether it reaches its position, or only that one, less often than before. */
        boolean declined(Chart chart) {
            Score score = score(chart);
            return score.right().after() < score.right().before() || score.only().after() < score.only().before();
        }

        private Score score(Chart chart) {
            Optional<Score.Pair> answered = answersBefore.size() < RUNS || answersAfter.size() < RUNS ? Optional.empty()
                    : Optional.of(new Score.Pair(share(answersBefore), share(answersAfter)));
            return new Score(before.question(), before.owner().title(), topic,
                    new Score.Pair(share(chart, before, Asked::reached), share(chart, after, Asked::reached)),
                    new Score.Pair(share(chart, before, Asked::onlyIt), share(chart, after, Asked::onlyIt)), answered);
        }

        private static double share(Chart chart, Asked asked, CharterReview.Check check) {
            return asked.byRun().headMap(RUNS).values().stream().filter(trip -> check.holds(asked, chart, trip)).count() / (double) RUNS;
        }

        private static double share(List<Boolean> answers) {
            return answers.stream().limit(RUNS).filter(yes -> yes).count() / (double) RUNS;
        }

        /** Only if it really was asked again, and never arrived. */
        private boolean lost(Chart chart) {
            return askedAgain() && after.timesReached(chart) == 0;
        }

        private boolean gone() {
            return answersAfter.size() == RUNS + AGAIN && !answersAfter.contains(true);
        }

        private boolean askedAgain() {
            return after.byRun().size() == RUNS + AGAIN;
        }

        /** It looks lost, but some of the answers that would show it are missing. */
        private boolean open(Chart chart) {
            Score score = score(chart);
            return Comparison.looksLost(score.right()) && !askedAgain() && after.timesReached(chart) == 0
                    || score.answered().filter(Comparison::looksLost).isPresent() && answersAfter.size() < RUNS + AGAIN
                            && !answersAfter.contains(true);
        }
    }

    /**
     * @param before     the org with the old charters
     * @param after      the same org with the new ones
     * @param changed    the titles of the positions whose charters differ
     * @param cases      with where the questions went before
     * @param allWritten whether the model wrote every kind of question for it
     */
    record Test(Chart before, Chart after, Set<String> changed, List<Case> cases, boolean allWritten) {}

    /** @param whose corrects who should get a question, as soon as it's known where the questions go */
    List<Comparison> run(List<Test> tests, Runnable whose) {
        Map<Chart, List<Asked>> after = new IdentityHashMap<>();
        tests.forEach(test -> after.put(test.after(), test.cases().stream().map(Case::after).toList()));
        work.follow(after, 0, RUNS);
        tests.forEach(test -> test.cases().removeIf(one -> one.before().byRun().headMap(RUNS).size() < RUNS
                || one.after().byRun().size() < RUNS));   // at the limit: half a comparison says nothing
        whose.run();
        checkAnswers(tests, RUNS, true);

        Map<Chart, List<Asked>> again = new IdentityHashMap<>();
        tests.forEach(test -> again.put(test.after(), test.cases().stream()
                .filter(one -> Comparison.looksLost(one.score(test.before()).right())).map(Case::after).toList()));
        work.follow(again, RUNS, RUNS + AGAIN);
        checkAnswers(tests, AGAIN, false);
        return tests.stream().map(this::compare).toList();
    }

    private Comparison compare(Test test) {
        Map<Score, Case> cases = new IdentityHashMap<>();
        List<Score> scores = new ArrayList<>();
        for (Case one : test.cases()) {
            Score score = one.score(test.before());
            cases.put(score, one);
            scores.add(score);
        }
        Comparison comparison = Comparison.of(scores, score -> !cases.get(score).lost(test.before()), score -> !cases.get(score).gone(), byHand);
        return test.allWritten() && !work.atLimit() && test.cases().stream().noneMatch(one -> one.open(test.before()))
                ? comparison : comparison.unfinished();
    }

    /** Routing can be right by the title alone while an agent's charter has nothing left to answer with (#46). */
    private void checkAnswers(List<Test> tests, int times, boolean first) {
        record Check(Case one, Position owner, List<Boolean> answers) {}
        List<Check> checks = new ArrayList<>();
        for (Test test : tests) {
            for (Case one : test.cases()) {
                Position before = one.answered();
                Position after = test.after().position(one.after().owner().title());
                if (before.answersFromCharter() && after.answersFromCharter()
                        && (test.changed().contains(before.title()) || test.changed().contains(after.title()))
                        && (first || one.score(test.before()).answered().filter(Comparison::looksLost).isPresent())) {
                    for (int i = 0; i < times; i++) {
                        checks.add(new Check(one, after, one.answersAfter()));
                        if (first) {
                            checks.add(new Check(one, before, one.answersBefore()));
                        }
                    }
                }
            }
        }
        List<Optional<Boolean>> answers = work.all(checks, check -> work.attempt("Whether some agents' charters still have the answer",
                () -> work.reviewer.hasAnswer(check.one().before().question(), check.owner())));
        for (int i = 0; i < checks.size(); i++) {
            answers.get(i).ifPresent(checks.get(i).answers()::add);
        }
    }
}
