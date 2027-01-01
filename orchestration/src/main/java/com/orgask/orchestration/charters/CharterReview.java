package com.orgask.orchestration.charters;

import com.orgask.core.Charter;
import com.orgask.graph.BindingKind;
import com.orgask.llm.LlmClient;
import com.orgask.llm.TokenUsage;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.Future;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Reviews the charters of an org without asking anyone (ADR-0028): a model writes questions from each charter, the real
 * router decides where they would go, and the differences are the findings.
 */
public final class CharterReview {

    /** Every question is routed this often. One run says little: the same question goes to different positions. */
    static final int RUNS = 2;
    /** And this much more often if a run wasn't as it should be, before it can become a finding. */
    static final int MORE_RUNS = 3;

    private static final int AT_ONCE = 16;
    /** Measured with muse-ember-1.1, see ADR-0028. */
    private static final double UNCLEAR = 0.3;
    private static final int CHARACTERS_PER_TOKEN = 4;
    private static final int ROUTER_PROMPT_TOKENS = 600;
    private static final int TOKENS_OUT = 450;

    private final LlmClient client;
    private final String model;
    private final Chart chart;
    private final int maxDepth;
    private final int maxFanOut;
    private final Duration pause;
    /** Every position that a question from the top can reach. The top itself asks, so it isn't tested. */
    private final List<Position> tested;

    /**
     * @param model     the model that routes this org's questions
     * @param maxDepth  how far down a question is passed on, as for real questions
     * @param maxFanOut how many reports one position may ask, as for real questions
     */
    public CharterReview(LlmClient client, String model, Position top, int maxDepth, int maxFanOut) {
        this(client, model, top, maxDepth, maxFanOut, Duration.ofSeconds(5));
    }

    /** @param pause before a call that failed is tried again; twice as long each time */
    CharterReview(LlmClient client, String model, Position top, int maxDepth, int maxFanOut, Duration pause) {
        this.client = client;
        this.model = model;
        this.chart = new Chart(top, maxDepth, maxFanOut);
        this.maxDepth = maxDepth;
        this.maxFanOut = maxFanOut;
        this.pause = pause;
        this.tested = chart.all().stream().filter(position -> position != top && chart.reachable(position.title())).toList();
        if (tested.isEmpty()) {
            throw new ReviewStopped("There is only one position, so every question goes to it. Nothing to review.");
        }
    }

    public Estimate estimate() {
        return estimate(Map.of());
    }

    /** @param before the charters from before edits by hand, by title; those that are the same now don't matter */
    public Estimate estimate(Map<String, Charter> before) {
        int questions = tested.size() * Reviewer.QUESTIONS;
        double routed = 0;
        double tokensIn = 0;
        for (Position position : tested) {
            List<Position> asking = new ArrayList<>(chart.above(position.title()));
            asking.add(position);
            for (Position at : asking) {
                if (!at.reports().isEmpty()) {
                    double calls = Reviewer.QUESTIONS * (RUNS + UNCLEAR * MORE_RUNS);
                    int characters = at.charter().summary().length() + at.reports().stream()
                            .mapToInt(report -> report.title().length() + report.charter().summary().length() + 100).sum();
                    routed += calls;
                    tokensIn += calls * (ROUTER_PROMPT_TOKENS + (double) characters / CHARACTERS_PER_TOKEN);
                }
            }
        }
        double others = tested.size() + 1 + RUNS * (UNCLEAR * questions
                + Reviewer.QUESTIONS * tested.stream().filter(Position::answersFromCharter).count());
        int charters = chart.all().stream().mapToInt(position -> position.charter().summary().length()).sum() / CHARACTERS_PER_TOKEN;
        tokensIn += others * (300 + 2.0 * charters / chart.all().size()) + charters;
        int calls = (int) Math.round(routed + others);
        // New questions run twice before and twice after, and about half of the review's twice more. Same calls are free.
        // Times 2.5 for the positions above that change as well, for asking again, and for all changes together (measured).
        int perSuggestion = (int) Math.round(6 + 2.5 * decisions() * RUNS * (2 * 0.8 * (Trials.TOPIC_QUESTIONS + 1.5 * Reviewer.QUESTIONS)
                + 0.8 * 0.5 * questions));
        return new Estimate(tested.size(), questions, calls, 3 * calls,
                new TokenUsage(Math.round(tokensIn), (long) calls * TOKENS_OUT, 0), perSuggestion,
                new TokenUsage(Math.round(perSuggestion * tokensIn / calls), (long) perSuggestion * TOKENS_OUT, 0),
                forEdits(before, questions, tokensIn / calls));
    }

    /**
     * Goes on until it's done or has used three times the estimated calls. Then it reports what it knows so far.
     *
     * @param progress what it's doing, for the person who waits; may be called from several threads
     * @throws ReviewStopped if the provider can't be used
     */
    public Review run(Consumer<String> progress) {
        return run(progress, estimate().mostCalls());
    }

    /**
     * Reviews, suggests changes for what other words can fix, and tests each of them. If several positions get the same
     * questions and their charters don't say who should answer, it stops there for a person to decide (ADR-0032).
     *
     * @param reviewed gets the review as soon as it's done
     * @throws ReviewStopped if the provider can't be used
     */
    public Step suggest(Consumer<String> progress, Consumer<Review> reviewed) {
        return suggest(progress, reviewed, estimate().mostCallsWithSuggestions());
    }

    Step suggest(Consumer<String> progress, Consumer<Review> reviewed, int mostCalls) {
        return suggest(Map.of(), progress, reviewed, edits -> {}, mostCalls);
    }

    /**
     * The same, and compares charters that somebody edited by hand with the ones before (ADR-0037).
     *
     * @param before the charters from before the edits, by title; those that are the same now don't matter
     * @param edited gets the result right after the review, if there is something to compare
     */
    public Step suggest(Map<String, Charter> before, Consumer<String> progress, Consumer<Review> reviewed, Consumer<Edits> edited) {
        return suggest(before, progress, reviewed, edited, estimate(before).mostCallsWithSuggestions());
    }

    Step suggest(Map<String, Charter> before, Consumer<String> progress, Consumer<Review> reviewed, Consumer<Edits> edited, int mostCalls) {
        List<String> titles = comparable(before);
        return with(progress, mostCalls, work -> {
            Run run = new Run(work, progress);
            Review review = run.review();
            reviewed.accept(review);
            if (!titles.isEmpty()) {
                Chart old = new Chart(chart.top().withCharters(titles.stream().collect(Collectors.toMap(Function.identity(), before::get))), maxDepth, maxFanOut);
                edited.accept(new EditTrial(old, chart, titles, work).run(run.asked, progress));
            }
            int forEdits = work.used().calls() - review.used().calls();
            Decider.Sorted sorted = new Decider(work, model, chart).sort(review);
            if (!sorted.decisions().isEmpty()) {
                return new Undecided(sorted.decisions(), sorted.more(), sorted.problems(), run.asked.stream()
                        .map(one -> new Undecided.Question(one.question(), one.owner().title())).toList(), work.used(), forEdits);
            }
            return new Trials(chart, maxDepth, maxFanOut, work, progress).suggest(sorted.problems(), run.asked);
        });
    }

    private Optional<Estimate.ForEdits> forEdits(Map<String, Charter> before, int questions, double tokensInPerCall) {
        List<String> titles = comparable(before);
        double routed = decisions() * RUNS * 0.8;   // same calls are free
        double perPosition = 2 + 2 * 2 * Trials.TOPIC_QUESTIONS * routed + 2 * Trials.TOPIC_QUESTIONS;
        long agents = titles.stream().filter(title -> chart.position(title).answersFromCharter()).count();
        int calls = (int) Math.round(titles.size() * perPosition + agents * 2 * 2 * RUNS * Trials.TOPIC_QUESTIONS + 0.5 * questions * routed);
        return titles.isEmpty() ? Optional.empty() : Optional.of(new Estimate.ForEdits(titles, calls,
                new TokenUsage(Math.round(calls * tokensInPerCall), (long) calls * TOKENS_OUT, 0)));
    }

    /** Those that had another charter, in the order of the org. */
    private List<String> comparable(Map<String, Charter> before) {
        return tested.stream().filter(position -> before.containsKey(position.title()) && !before.get(position.title()).equals(position.charter()))
                .map(Position::title).toList();
    }

    /** How many positions choose whom to ask on the way of one question, on average. */
    private double decisions() {
        return tested.stream().mapToLong(position -> Stream.concat(chart.above(position.title()).stream(), Stream.of(position))
                .filter(at -> !at.reports().isEmpty()).count()).average().orElse(0);
    }

    /**
     * Goes on where a review stopped for decisions.
     *
     * @param owners who answers, for each decision; empty to leave it as it is
     * @throws ReviewStopped if the org has changed since, or the provider can't be used
     */
    public Suggestions suggest(Undecided open, List<String> owners, Consumer<String> progress) {
        if (owners.size() != open.decisions().size()) {
            throw new IllegalArgumentException("%d decisions, but %d answers".formatted(open.decisions().size(), owners.size()));
        }
        Stream.of(owners.stream().filter(owner -> !owner.isEmpty()), open.questions().stream().map(Undecided.Question::owner),
                open.decisions().stream().flatMap(decision -> decision.candidates().stream()).map(Undecided.Candidate::title),
                open.others().stream().flatMap(problem -> Stream.concat(problem.mayAnswer().stream(), problem.mayChange().stream())))
                .flatMap(titles -> titles).filter(title -> chart.position(title) == null).findFirst().ifPresent(title -> {
                    throw new ReviewStopped("The file has changed since the review: it has no position %s. Run this again.".formatted(title));
                });
        List<Problem> problems = new ArrayList<>();
        for (int i = 0; i < owners.size(); i++) {
            if (!owners.get(i).isEmpty()) {
                problems.add(Decider.decided(open.decisions().get(i), owners.get(i), chart));
            }
        }
        problems.addAll(open.others());
        List<Asked> asked = open.questions().stream().map(one -> new Asked(one.text(), chart.position(one.owner()))).toList();
        return Work.with(client, model, estimate().mostCallsWithSuggestions() + open.forEdits(), AT_ONCE, pause, progress, open.used(),
                work -> new Trials(chart, maxDepth, maxFanOut, work, progress).suggest(problems, asked));
    }

    Review run(Consumer<String> progress, int mostCalls) {
        return with(progress, mostCalls, work -> new Run(work, progress).review());
    }

    private <T> T with(Consumer<String> progress, int mostCalls, Function<Work, T> job) {
        return Work.with(client, model, mostCalls, AT_ONCE, pause, progress, job);
    }

    /** What a real question gets there is a decline (RuleBasedRouter). Managers can still pass it on. */
    private static boolean nobodyAnswers(Position position) {
        return position.reports().isEmpty() && !position.held() && position.answeredBy() != BindingKind.AGENT;
    }

    private final class Run {

        private final Work work;
        private final Consumer<String> progress;
        private final List<Finding> findings = new ArrayList<>();
        /** The test questions behind the numbers. */
        private final List<Asked> asked = new ArrayList<>();

        Run(Work work, Consumer<String> progress) {
            this.work = work;
            this.progress = progress;
        }

        Review review() {
            progress.accept("Writing questions from %d charters".formatted(tested.size()));
            Future<List<Finding.DifferentFacts>> facts = work.start(() -> work.reviewer.contradictions(chart.all()));
            List<Optional<List<String>>> written = work.all(tested, position -> work.attempt(
                    "What the charter of %s means".formatted(position.title()), () -> work.reviewer.questionsFor(position)));

            for (int i = 0; i < tested.size(); i++) {
                for (String question : written.get(i).orElse(List.of())) {
                    asked.add(new Asked(question, tested.get(i)));
                }
            }
            progress.accept("Following %d questions through the org, %d times each".formatted(asked.size(), RUNS));
            work.follow(chart, asked, 0, RUNS);
            asked.removeIf(one -> one.runs().size() < RUNS);   // at the limit: one run says nothing
            List<Asked> unclear = asked.stream().filter(one -> share(one, Asked::onlyIt) < 1).toList();
            if (!unclear.isEmpty()) {
                progress.accept("%d of them went somewhere else at least once: %d more times".formatted(unclear.size(), MORE_RUNS));
                    work.follow(chart, unclear, RUNS, RUNS + MORE_RUNS);
            }
            List<Asked> several = needSeveral(unclear);
            asked.removeAll(several);

            List<Position> agents = tested.stream().filter(Position::answersFromCharter).toList();
            if (!agents.isEmpty()) {
                progress.accept("Checking whether the agents' charters contain the answers");
            }
            List<Finding> cannotAnswer = new ArrayList<>();
            OptionalDouble hasAnswer = checkAnswers(asked, agents, cannotAnswer);
            overlaps(asked);
            unnamed(asked);
            for (int i = 0; i < tested.size(); i++) {
                // A manager's charter may only name what the reports answer. Too vague, and their questions get stuck.
                if (tested.get(i).reports().isEmpty() && written.get(i).filter(List::isEmpty).isPresent()) {
                    findings.add(new Finding.TooThin(tested.get(i).title()));
                }
            }
            findings.addAll(contradictions(facts));
            findings.addAll(cannotAnswer);
            List<String> vacant = tested.stream().filter(CharterReview::nobodyAnswers).map(Position::title).toList();
            if (!vacant.isEmpty()) {
                findings.add(new Finding.Vacant(vacant));
            }
            List<String> tooDeep = chart.all().stream().map(Position::title).filter(title -> !chart.reachable(title)).toList();
            if (!tooDeep.isEmpty()) {
                findings.add(new Finding.TooDeep(tooDeep, maxDepth));
            }
            return new Review(asked.size(), several.stream().map(Asked::question).toList(), average(asked, Asked::reached),
                    average(asked, Asked::onlyIt), hasAnswer, results(asked), List.copyOf(findings), work.notChecked(), work.used());
        }

        /** Over the first runs only: the others were added because the question looked bad, so they would tilt the average. */
        private double share(Asked one, Check check) {
            return one.runs().stream().limit(RUNS).filter(trip -> check.holds(one, chart, trip)).count() / (double) RUNS;
        }

        private double average(Collection<Asked> questions, Check check) {
            return questions.stream().mapToDouble(one -> share(one, check)).average().orElse(0);
        }

        // -------------------------------------------------------------- what follows from the questions

        /** Questions for which several positions are right. Both checks have to say so: it hides a finding. */
        private List<Asked> needSeveral(List<Asked> unclear) {
            List<Asked> shared = unclear.stream().filter(one -> one.mostly(one.timesReached(chart)) && !one.others(chart).isEmpty()).toList();
            List<Boolean> several = work.all(shared, one -> {
                List<Position> asked = new ArrayList<>(List.of(one.owner()));
                one.others(chart).keySet().forEach(title -> asked.add(chart.position(title)));
                return work.attempt("Whether some questions need several positions", () -> {
                    for (int i = 0; i < RUNS; i++) {
                        if (!work.reviewer.needsSeveral(one.question(), asked)) {
                            return false;
                        }
                    }
                    return true;
                }).orElse(false);
            });
            List<Asked> found = new ArrayList<>();
            for (int i = 0; i < shared.size(); i++) {
                if (several.get(i)) {
                    found.add(shared.get(i));
                }
            }
            return found;
        }

        private OptionalDouble checkAnswers(List<Asked> asked, List<Position> agents, List<Finding> cannotAnswer) {
            List<Asked> forAgents = asked.stream().filter(one -> agents.contains(one.owner())).toList();
            List<Optional<Integer>> times = work.all(forAgents, one -> work.attempt("Whether some agents' charters contain the answer", () -> {
                int yes = 0;
                for (int i = 0; i < RUNS; i++) {
                    yes += work.reviewer.hasAnswer(one.question(), one.owner()) ? 1 : 0;
                }
                return yes;
            }));
            Map<String, List<String>> without = new LinkedHashMap<>();
            for (int i = 0; i < forAgents.size(); i++) {
                if (times.get(i).equals(Optional.of(0))) {
                    without.computeIfAbsent(forAgents.get(i).owner().title(), title -> new ArrayList<>())
                            .add(forAgents.get(i).question());
                }
            }
            without.forEach((title, questions) -> cannotAnswer.add(new Finding.AgentCannotAnswer(title, List.copyOf(questions))));
            return times.stream().flatMap(Optional::stream).mapToDouble(yes -> yes / (double) RUNS).average();
        }

        /**
         * One finding for the same positions, the one with the most questions first. A manager who keeps the question is
         * another matter: leaving the topic to others would cut off the position below.
         */
        private void overlaps(List<Asked> asked) {
            Map<Set<String>, List<Finding.Shared>> groups = new LinkedHashMap<>();
            Map<String, List<Finding.Missed>> kept = new LinkedHashMap<>();
            for (Asked one : asked) {
                Map<String, Integer> others = one.others(chart);
                for (Position manager : chart.above(one.owner().title())) {
                    Integer times = others.remove(manager.title());
                    if (times != null) {
                        kept.computeIfAbsent(manager.title(), title -> new ArrayList<>())
                                .add(new Finding.Missed(one.question(), one.owner().title(), times, one.runs().size()));
                    }
                }
                if (!others.isEmpty()) {
                    Set<String> titles = new TreeSet<>(others.keySet());
                    titles.add(one.owner().title());
                    groups.computeIfAbsent(titles, group -> new ArrayList<>()).add(new Finding.Shared(one.question(),
                            one.owner().title(), !one.mostly(one.timesReached(chart)), others, one.runs().size()));
                }
            }
            groups.entrySet().stream().sorted(Comparator.comparingInt(group -> -group.getValue().size())).forEach(group ->
                    findings.add(new Finding.Overlap(List.copyOf(group.getKey()), List.copyOf(group.getValue()))));
            kept.forEach((manager, questions) -> findings.add(new Finding.KeptByManager(manager, List.copyOf(questions))));
        }

        /** Questions that mostly got stuck, by the charter that has to change. */
        private void unnamed(List<Asked> asked) {
            Map<String, List<Finding.Missed>> missed = new LinkedHashMap<>();
            for (Asked one : asked) {
                int times = one.runs().size() - one.timesReached(chart);
                if (one.mostly(times) && one.others(chart).isEmpty()) {
                    missed.computeIfAbsent(stuckAt(one), title -> new ArrayList<>())
                            .add(new Finding.Missed(one.question(), one.owner().title(), times, one.runs().size()));
                }
            }
            missed.forEach((title, questions) -> findings.add(new Finding.Unnamed(title, List.copyOf(questions))));
        }

        /**
         * The first position on the way down that the question wasn't passed to, in most of the runs that missed. Whoever
         * decided that read only this charter, not the ones below it.
         */
        private String stuckAt(Asked one) {
            List<String> way = Stream.concat(chart.above(one.owner().title()).stream(), Stream.of(one.owner()))
                    .map(Position::title).toList();
            Map<String, Long> times = one.runs().stream().filter(trip -> !one.reached(chart, trip))
                    .map(trip -> way.stream().filter(title -> !trip.seen().contains(title)).findFirst().orElse(way.getLast()))
                    .collect(Collectors.groupingBy(title -> title, TreeMap::new, Collectors.counting()));
            return Collections.max(times.entrySet(), Map.Entry.comparingByValue()).getKey();
        }

        private List<Review.PositionResult> results(List<Asked> asked) {
            return tested.stream().map(position -> {
                List<Asked> own = asked.stream().filter(one -> one.owner() == position).toList();
                Set<String> others = new TreeSet<>();
                own.forEach(one -> others.addAll(one.others(chart).keySet()));
                return new Review.PositionResult(position.title(), own.size(), average(own, Asked::reached),
                        average(own, Asked::onlyIt), List.copyOf(others));
            }).toList();
        }

        /** Everything else worked by now. So whatever is wrong, it's this one long request. */
        private List<Finding.DifferentFacts> contradictions(Future<List<Finding.DifferentFacts>> facts) {
            try {
                return Work.get(facts);
            } catch (NoAnswer | ReviewStopped e) {
                work.missing("Whether charters contradict each other: " + e.getMessage());
                return List.of();
            }
        }
    }

    interface Check {
        boolean holds(Asked one, Chart chart, Chart.Trip trip);
    }
}
