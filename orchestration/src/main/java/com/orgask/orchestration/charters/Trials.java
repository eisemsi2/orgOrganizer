package com.orgask.orchestration.charters;

import com.orgask.core.Charter;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Consumer;
import java.util.stream.IntStream;

/** Suggests changes for what a review found, and tests each of them on questions that the suggesting model never saw. */
final class Trials {

    static final int TOPIC_QUESTIONS = 6;
    /** What looks lost is asked this much more often before it counts. */
    static final int AGAIN = 5;

    private static final int RUNS = CharterReview.RUNS;

    private final Chart chart;
    private final int maxDepth;
    private final int maxFanOut;
    private final Work work;
    private final Consumer<String> progress;

    Trials(Chart chart, int maxDepth, int maxFanOut, Work work, Consumer<String> progress) {
        this.chart = chart;
        this.maxDepth = maxDepth;
        this.maxFanOut = maxFanOut;
        this.work = work;
        this.progress = progress;
    }

    /**
     * One question before and after a change.
     *
     * @param topic   the topic of the change if the question was written for it
     * @param answers whether the owner's charter has the answer, asked again and again: before and after
     */
    private record Case(Asked before, Asked after, boolean topic, List<Boolean> answersBefore, List<Boolean> answersAfter) {

        Case(Asked before, boolean topic) {
            this(before, new Asked(before.question(), before.owner()), topic, new ArrayList<>(), new ArrayList<>());
        }
    }

    /**
     * Several suggestions at once if they're tested together.
     *
     * @param allWritten whether the model wrote every kind of question for it
     */
    private record Trial(List<Suggestion> suggestions, Chart after, List<Case> cases, List<String> moved, boolean allWritten) {

        Set<String> titles() {
            Set<String> titles = new HashSet<>();
            suggestions.forEach(suggestion -> titles.addAll(suggestion.titles()));
            return titles;
        }
    }

    /** @param asked the review's questions, with where they went, or without if that was in another process */
    Suggestions suggest(List<Problem> problems, Collection<Asked> asked) {
        if (problems.isEmpty()) {
            return new Suggestions(List.of(), Optional.empty(), List.of(), List.of(), List.of(), List.of(), work.used());
        }
        progress.accept("Looking for changes that would fix %d of the findings".formatted(
                problems.stream().map(Problem::number).distinct().count()));
        List<Suggestion> suggestions = work.attempt("What to change",
                () -> work.suggester.suggestionsFor(problems, chart)).orElse(List.of());
        if (suggestions.isEmpty()) {
            return new Suggestions(List.of(), Optional.empty(), List.of(), without(problems, suggestions), withoutChange(problems, suggestions),
                    work.notChecked(), work.used());
        }
        progress.accept("Testing %d change%s on new questions".formatted(suggestions.size(), suggestions.size() == 1 ? "" : "s"));
        Set<String> seen = new HashSet<>();
        problems.forEach(problem -> problem.questions().forEach(line -> seen.add(line.question())));
        List<Asked> others = asked.stream().filter(one -> !seen.contains(one.question())).toList();
        work.follow(chart, others.stream().filter(one -> one.runs().isEmpty()).toList(), 0, RUNS);
        List<Trial> trials = trials(suggestions, seen, others);
        List<Comparison> comparisons = run(trials);

        List<Suggestions.Tried> tried = IntStream.range(0, trials.size()).mapToObj(i -> new Suggestions.Tried(suggestions.get(i),
                changes(trials.get(i)), comparisons.get(i), List.copyOf(trials.get(i).moved()))).toList();
        List<Trial> offered = IntStream.range(0, trials.size()).boxed()
                .filter(i -> comparisons.get(i).offered())
                .sorted(Comparator.comparing(i -> comparisons.get(i).verdict()))   // as they're listed: the first one wins
                .map(trials::get).toList();
        List<Suggestion> fitting = Suggestion.fitting(chart.top(), offered.stream().map(trial -> trial.suggestions().getFirst()).toList());
        List<Suggestion> conflicting = offered.stream().map(trial -> trial.suggestions().getFirst())
                .filter(suggestion -> !fitting.contains(suggestion)).toList();
        return new Suggestions(tried, together(offered, fitting), conflicting, without(problems, suggestions),
                withoutChange(problems, suggestions), work.notChecked(), work.used());
    }

    private static List<Integer> without(List<Problem> problems, List<Suggestion> suggestions) {
        return problems.stream().filter(problem -> !problem.settled()).map(Problem::number).distinct()
                .filter(number -> suggestions.stream().noneMatch(suggestion -> suggestion.finding() == number)).toList();
    }

    /** By topic, because one finding can have several, and a person may have decided this one. */
    private static List<Suggestions.Settled> withoutChange(List<Problem> problems, List<Suggestion> suggestions) {
        return problems.stream().filter(Problem::settled)
                .filter(problem -> suggestions.stream().noneMatch(suggestion -> suggestion.finding() == problem.number()
                        && suggestion.topic().equals(problem.topic())))
                .map(problem -> new Suggestions.Settled(problem.topic(), problem.mayAnswer().getFirst())).toList();
    }

    // ------------------------------------------------------------------ the questions

    private List<Trial> trials(List<Suggestion> suggestions, Set<String> seen, List<Asked> others) {
        // What one change takes away on purpose is no accident in the test of another.
        Chart all = after(Suggestion.fitting(chart.top(), suggestions));
        record Wanted(int trial, boolean topic, Position owner) {}
        List<Wanted> wanted = new ArrayList<>();
        List<Chart> afters = suggestions.stream().map(suggestion -> after(List.of(suggestion))).toList();
        for (int i = 0; i < suggestions.size(); i++) {
            wanted.add(new Wanted(i, true, chart.position(suggestions.get(i).owner())));
            for (String title : suggestions.get(i).titles().stream().sorted().toList()) {
                if (chart.position(title) != chart.top()) {   // questions start there, so none is meant for it
                    wanted.add(new Wanted(i, false, chart.position(title)));
                }
            }
        }
        List<Optional<List<String>>> written = work.all(wanted, one -> work.attempt("Some questions for the tests", () -> one.topic()
                ? work.reviewer.questionsAbout(suggestions.get(one.trial()).topic(), afters.get(one.trial()).position(one.owner().title()))
                : work.reviewer.questionsFor(keeps(one.owner(), afters.get(one.trial()), all))));

        List<Trial> trials = new ArrayList<>();
        List<Asked> fresh = new ArrayList<>();
        for (int i = 0; i < suggestions.size(); i++) {
            Set<String> taken = new HashSet<>(seen);
            List<Case> cases = new ArrayList<>();
            int number = i;
            Trial trial = new Trial(List.of(suggestions.get(i)), afters.get(i), cases, new ArrayList<>(), IntStream.range(0, wanted.size())
                    .allMatch(j -> wanted.get(j).trial() != number || written.get(j).isPresent()));
            for (Asked other : others) {
                if (other.runs().stream().anyMatch(trip -> chart.read(trip, trial.titles()))) {
                    cases.add(new Case(other, false));
                }
                taken.add(other.question());
            }
            for (int j = 0; j < wanted.size(); j++) {
                if (wanted.get(j).trial() == i) {
                    for (String question : written.get(j).orElse(List.of())) {
                        if (taken.add(question)) {
                            Asked before = new Asked(question, wanted.get(j).owner());
                            fresh.add(before);
                            cases.add(new Case(before, wanted.get(j).topic()));
                        }
                    }
                }
            }
            trials.add(trial);
        }
        work.follow(chart, fresh, 0, RUNS);
        return trials;
    }

    /** What the position answered so far, without what now is left to others on purpose. */
    private static Position keeps(Position before, Chart after, Chart all) {
        Optional<String> leaves = after.position(before.title()).charter().leavesToOthers();
        Optional<String> leavesInAll = all.position(before.title()).charter().leavesToOthers();
        return before.withCharters(Map.of(before.title(),
                new Charter(before.charter().answers(), leavesInAll.or(() -> leaves), before.charter().knows())));
    }

    // ------------------------------------------------------------------ before and after

    private List<Comparison> run(List<Trial> trials) {
        Map<Chart, List<Asked>> after = new IdentityHashMap<>();
        trials.forEach(trial -> after.put(trial.after(), trial.cases().stream().map(Case::after).toList()));
        work.follow(after, 0, RUNS);
        trials.forEach(trial -> trial.cases().removeIf(one -> one.before().byRun().headMap(RUNS).size() < RUNS
                || one.after().byRun().size() < RUNS));   // at the limit: half a comparison says nothing
        checkAnswers(trials, RUNS, true);
        moveAlong(trials);

        Map<Chart, List<Asked>> again = new IdentityHashMap<>();
        trials.forEach(trial -> again.put(trial.after(), trial.cases().stream()
                .filter(one -> Comparison.looksLost(score(trial, one).right())).map(Case::after).toList()));
        work.follow(again, RUNS, RUNS + AGAIN);
        checkAnswers(trials, AGAIN, false);

        return trials.stream().map(trial -> {
            Map<Score, Case> cases = new IdentityHashMap<>();
            List<Score> scores = new ArrayList<>();
            for (Case one : trial.cases()) {
                Score score = score(trial, one);
                cases.put(score, one);
                scores.add(score);
            }
            Comparison comparison = Comparison.of(scores, score -> !lost(cases.get(score)), score -> !gone(cases.get(score)));
            return trial.allWritten() && !work.atLimit() && trial.cases().stream().noneMatch(one -> openQuestion(trial, one))
                    ? comparison : comparison.unfinished();
        }).toList();
    }

    /** Only if it really was asked again, and never arrived. */
    private boolean lost(Case one) {
        return askedAgain(one) && one.after().timesReached(chart) == 0;
    }

    private static boolean gone(Case one) {
        return one.answersAfter().size() == RUNS + AGAIN && !one.answersAfter().contains(true);
    }

    private static boolean askedAgain(Case one) {
        return one.after().byRun().size() == RUNS + AGAIN;
    }

    /** It looks lost, but some of the answers that would show it are missing. */
    private boolean openQuestion(Trial trial, Case one) {
        Score score = score(trial, one);
        return Comparison.looksLost(score.right()) && !askedAgain(one) && one.after().timesReached(chart) == 0
                || score.answered().filter(Comparison::looksLost).isPresent() && one.answersAfter().size() < RUNS + AGAIN
                        && !one.answersAfter().contains(true);
    }

    private Score score(Trial trial, Case one) {
        Optional<Score.Pair> answered = one.answersBefore().size() < RUNS || one.answersAfter().size() < RUNS ? Optional.empty()
                : Optional.of(new Score.Pair(share(one.answersBefore()), share(one.answersAfter())));
        return new Score(one.before().question(), one.before().owner().title(), one.topic(),
                new Score.Pair(share(one.before(), Asked::reached), share(one.after(), Asked::reached)),
                new Score.Pair(share(one.before(), Asked::onlyIt), share(one.after(), Asked::onlyIt)), answered);
    }

    private double share(Asked asked, CharterReview.Check check) {
        return asked.byRun().headMap(RUNS).values().stream().filter(trip -> check.holds(asked, chart, trip)).count() / (double) RUNS;
    }

    private static double share(List<Boolean> answers) {
        return answers.stream().limit(RUNS).filter(yes -> yes).count() / (double) RUNS;
    }

    /** Routing can be right by the title alone while an agent's charter has nothing left to answer with (#46). */
    private void checkAnswers(List<Trial> trials, int times, boolean first) {
        record Check(Case one, Position owner, List<Boolean> answers) {}
        List<Check> checks = new ArrayList<>();
        for (Trial trial : trials) {
            for (Case one : trial.cases()) {
                Position before = one.before().owner();
                if (before.answersFromCharter() && trial.titles().contains(before.title())
                        && (first || score(trial, one).answered().filter(Comparison::looksLost).isPresent())) {
                    for (int i = 0; i < times; i++) {
                        checks.add(new Check(one, trial.after().position(before.title()), one.answersAfter()));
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

    /**
     * A decision takes its questions along: if refunds now belong to Billing, a question about refunds that Support used to
     * get isn't lost. The model has to say twice that it's about the topic, because that hides a loss.
     */
    private void moveAlong(List<Trial> trials) {
        record Moved(Trial trial, Case one, List<Suggestion> to) {}
        List<Moved> candidates = new ArrayList<>();
        for (Trial trial : trials) {
            for (Case one : trial.cases()) {
                Score score = score(trial, one);
                if (!one.topic() && (score.right().after() < score.right().before() || score.only().after() < score.only().before())) {
                    List<Suggestion> to = trial.suggestions().stream().filter(suggestion ->
                            !suggestion.owner().equals(one.before().owner().title()) && one.after().runs().stream()
                                    .anyMatch(trip -> trip.ends().stream().anyMatch(end -> chart.inBranch(end, suggestion.owner())))).toList();
                    if (!to.isEmpty()) {
                        candidates.add(new Moved(trial, one, to));
                    }
                }
            }
        }
        List<Boolean> moved = work.all(candidates, candidate -> work.attempt("Whether some questions are about a topic that moves", () ->
                candidate.to().stream().anyMatch(suggestion -> IntStream.range(0, RUNS).allMatch(i ->
                        work.reviewer.isAbout(candidate.one().before().question(), suggestion.topic())))).orElse(false));
        for (int i = 0; i < candidates.size(); i++) {
            if (moved.get(i)) {
                Moved candidate = candidates.get(i);
                candidate.trial().cases().remove(candidate.one());
                candidate.trial().moved().add(candidate.one().before().question());
            }
        }
    }

    // ------------------------------------------------------------------ all of them together

    private Optional<Suggestions.Together> together(List<Trial> offered, List<Suggestion> fitting) {
        if (fitting.size() < 2) {
            return Optional.empty();
        }
        progress.accept("Testing %d of them together".formatted(fitting.size()));
        Map<String, Case> cases = new LinkedHashMap<>();
        List<Trial> parts = offered.stream().filter(trial -> fitting.containsAll(trial.suggestions())).toList();
        for (Trial trial : parts) {
            trial.cases().forEach(one -> cases.merge(one.before().question(), new Case(one.before(), one.topic()),
                    (known, other) -> known.topic() ? known : other));
        }
        Trial all = new Trial(fitting, after(fitting), new ArrayList<>(cases.values()), new ArrayList<>(),
                parts.stream().allMatch(Trial::allWritten));
        return Optional.of(new Suggestions.Together(fitting, run(List.of(all)).getFirst()));
    }

    private Chart after(List<Suggestion> suggestions) {
        return new Chart(Suggestion.apply(chart.top(), suggestions).orElseThrow(), maxDepth, maxFanOut);
    }

    private List<Suggestions.Change> changes(Trial trial) {
        return chart.all().stream().filter(position -> trial.titles().contains(position.title())).map(position ->
                new Suggestions.Change(position.title(), position.charter(), trial.after().position(position.title()).charter())).toList();
    }
}
