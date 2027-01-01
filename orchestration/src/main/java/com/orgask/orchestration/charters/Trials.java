package com.orgask.orchestration.charters;

import com.orgask.core.Charter;
import com.orgask.orchestration.charters.BeforeAfter.Case;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashSet;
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
     * @param suggestions several at once if they're tested together
     * @param moved       questions that go along with a topic, so they don't count
     */
    private record Trial(List<Suggestion> suggestions, BeforeAfter.Test test, List<String> moved) {

        List<Case> cases() {
            return test.cases();
        }
    }

    private Trial trial(List<Suggestion> suggestions, Chart after, List<Case> cases, boolean allWritten) {
        Set<String> changed = new HashSet<>();
        suggestions.forEach(suggestion -> changed.addAll(suggestion.titles()));
        return new Trial(suggestions, new BeforeAfter.Test(chart, after, changed, cases, allWritten), new ArrayList<>());
    }

    private static Case asked(Asked before, boolean topic) {
        return new Case(before, new Asked(before.question(), before.owner()), topic);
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
            Trial trial = trial(List.of(suggestions.get(i)), afters.get(i), cases, IntStream.range(0, wanted.size())
                    .allMatch(j -> wanted.get(j).trial() != number || written.get(j).isPresent()));
            for (Asked other : others) {
                if (other.runs().stream().anyMatch(trip -> chart.read(trip, trial.test().changed()))) {
                    cases.add(asked(other, false));
                }
                taken.add(other.question());
            }
            for (int j = 0; j < wanted.size(); j++) {
                if (wanted.get(j).trial() == i) {
                    for (String question : written.get(j).orElse(List.of())) {
                        if (taken.add(question)) {
                            Asked before = new Asked(question, wanted.get(j).owner());
                            fresh.add(before);
                            cases.add(asked(before, wanted.get(j).topic()));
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
        return new BeforeAfter(work, false).run(trials.stream().map(Trial::test).toList(), () -> moveAlong(trials));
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
                if (!one.topic() && one.declined(chart)) {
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
            trial.cases().forEach(one -> cases.merge(one.before().question(), asked(one.before(), one.topic()),
                    (known, other) -> known.topic() ? known : other));
        }
        Trial all = trial(fitting, after(fitting), new ArrayList<>(cases.values()), parts.stream().allMatch(part -> part.test().allWritten()));
        return Optional.of(new Suggestions.Together(fitting, run(List.of(all)).getFirst()));
    }

    private Chart after(List<Suggestion> suggestions) {
        return new Chart(Suggestion.apply(chart.top(), suggestions).orElseThrow(), maxDepth, maxFanOut);
    }

    private List<Suggestions.Change> changes(Trial trial) {
        return chart.all().stream().filter(position -> trial.test().changed().contains(position.title())).map(position ->
                new Suggestions.Change(position.title(), position.charter(), trial.test().after().position(position.title()).charter())).toList();
    }
}
