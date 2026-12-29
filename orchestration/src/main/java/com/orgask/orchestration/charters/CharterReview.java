package com.orgask.orchestration.charters;

import com.orgask.graph.BindingKind;
import com.orgask.llm.LlmClient;
import com.orgask.llm.TokenUsage;
import com.orgask.orchestration.routing.LlmRouter;
import com.orgask.orchestration.routing.Router;
import com.orgask.orchestration.routing.RuleBasedRouter;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.Consumer;
import java.util.function.Supplier;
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
        this.pause = pause;
        this.tested = chart.all().stream().filter(position -> position != top && chart.reachable(position.title())).toList();
        if (tested.isEmpty()) {
            throw new ReviewStopped("There is only one position, so every question goes to it. Nothing to review.");
        }
    }

    public Estimate estimate() {
        int questions = tested.size() * Reviewer.QUESTIONS;
        double routed = 0;
        double tokensIn = 0;
        for (Position position : tested) {
            List<Position> asking = new ArrayList<>(chart.above(position.title()));
            asking.add(position);
            for (Position at : asking) {
                if (!at.reports().isEmpty()) {
                    double calls = Reviewer.QUESTIONS * (RUNS + UNCLEAR * MORE_RUNS);
                    int characters = at.charter().length() + at.reports().stream()
                            .mapToInt(report -> report.title().length() + report.charter().length() + 100).sum();
                    routed += calls;
                    tokensIn += calls * (ROUTER_PROMPT_TOKENS + (double) characters / CHARACTERS_PER_TOKEN);
                }
            }
        }
        double others = tested.size() + 1 + RUNS * (UNCLEAR * questions
                + Reviewer.QUESTIONS * tested.stream().filter(CharterReview::answersFromCharter).count());
        int charters = chart.all().stream().mapToInt(position -> position.charter().length()).sum() / CHARACTERS_PER_TOKEN;
        tokensIn += others * (300 + 2.0 * charters / chart.all().size()) + charters;
        int calls = (int) Math.round(routed + others);
        return new Estimate(tested.size(), questions, calls, 3 * calls,
                new TokenUsage(Math.round(tokensIn), (long) calls * TOKENS_OUT, 0));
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

    Review run(Consumer<String> progress, int mostCalls) {
        MeteredClient metered = new MeteredClient(client, mostCalls, AT_ONCE, pause, progress);
        ExecutorService workers = Executors.newFixedThreadPool(AT_ONCE);
        try {
            return new Run(metered, workers, progress).review();
        } finally {
            workers.shutdownNow();
        }
    }

    /** People know more than their charter says. An agent at the bottom knows nothing else. */
    private static boolean answersFromCharter(Position position) {
        return position.hasAgent() && position.reports().isEmpty();
    }

    /** What a real question gets there is a decline (RuleBasedRouter). Managers can still pass it on. */
    private static boolean nobodyAnswers(Position position) {
        return position.reports().isEmpty() && !position.held() && position.answeredBy() != BindingKind.AGENT;
    }

    /** A test question, whom it was written for, and where it went in each run. */
    private record Asked(String question, Position owner, List<Chart.Trip> runs) {}

    private final class Run {

        private final MeteredClient metered;
        private final Reviewer reviewer;
        private final Router router;
        private final ExecutorService workers;
        private final Consumer<String> progress;
        private final List<Finding> findings = new ArrayList<>();
        private final Set<String> notChecked = Collections.synchronizedSet(new LinkedHashSet<>());

        Run(MeteredClient metered, ExecutorService workers, Consumer<String> progress) {
            this.metered = metered;
            this.reviewer = new Reviewer(metered, model);
            this.router = new LlmRouter(metered, model, new RuleBasedRouter());
            this.workers = workers;
            this.progress = progress;
        }

        Review review() {
            progress.accept("Writing questions from %d charters".formatted(tested.size()));
            Future<List<Finding.DifferentFacts>> facts = workers.submit(() -> reviewer.contradictions(chart.all()));
            List<Optional<List<String>>> written = all(tested, position -> attempt(
                    "What the charter of %s means".formatted(position.title()), () -> reviewer.questionsFor(position)));

            List<Asked> asked = new ArrayList<>();
            for (int i = 0; i < tested.size(); i++) {
                for (String question : written.get(i).orElse(List.of())) {
                    asked.add(new Asked(question, tested.get(i), new ArrayList<>()));
                }
            }
            progress.accept("Following %d questions through the org, %d times each".formatted(asked.size(), RUNS));
            route(asked, RUNS);
            asked.removeIf(one -> one.runs().size() < RUNS);   // at the limit: one run says nothing
            List<Asked> unclear = asked.stream().filter(one -> share(one, this::onlyIt) < 1).toList();
            if (!unclear.isEmpty()) {
                progress.accept("%d of them went somewhere else at least once: %d more times".formatted(unclear.size(), MORE_RUNS));
                route(unclear, MORE_RUNS);
            }
            List<Asked> several = needSeveral(unclear);
            asked.removeAll(several);

            List<Position> agents = tested.stream().filter(CharterReview::answersFromCharter).toList();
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
            return new Review(asked.size(), several.stream().map(Asked::question).toList(), average(asked, this::reached),
                    average(asked, this::onlyIt), hasAnswer, results(asked), List.copyOf(findings), List.copyOf(notChecked), metered.used());
        }

        private void route(List<Asked> questions, int times) {
            List<Asked> jobs = new ArrayList<>();
            for (int i = 0; i < times; i++) {
                jobs.addAll(questions);
            }
            List<Optional<Chart.Trip>> trips = all(jobs, one ->
                    attempt("Where some questions go", () -> chart.follow(router, one.question())));
            for (int i = 0; i < jobs.size(); i++) {
                trips.get(i).ifPresent(jobs.get(i).runs()::add);
            }
        }

        // -------------------------------------------------------------- one question

        private boolean reached(Asked one, Chart.Trip trip) {
            return trip.ends().stream().anyMatch(title -> chart.inBranch(title, one.owner().title()));
        }

        private boolean onlyIt(Asked one, Chart.Trip trip) {
            return reached(one, trip) && trip.ends().stream().allMatch(title -> chart.inBranch(title, one.owner().title()));
        }

        /** Over the first runs only: the others were added because the question looked bad, so they would tilt the average. */
        private double share(Asked one, Check check) {
            return one.runs().stream().limit(RUNS).filter(trip -> check.holds(one, trip)).count() / (double) RUNS;
        }

        private double average(Collection<Asked> questions, Check check) {
            return questions.stream().mapToDouble(one -> share(one, check)).average().orElse(0);
        }

        private boolean mostly(Asked one, int times) {
            return 2 * times > one.runs().size();
        }

        private int timesReached(Asked one) {
            return (int) one.runs().stream().filter(trip -> reached(one, trip)).count();
        }

        /** Who else got it in most runs, and how often. */
        private Map<String, Integer> others(Asked one) {
            Map<String, Integer> times = new TreeMap<>();
            one.runs().forEach(trip -> trip.ends().stream().filter(title -> !chart.inBranch(title, one.owner().title()))
                    .forEach(title -> times.merge(title, 1, Integer::sum)));
            times.values().removeIf(count -> !mostly(one, count));
            return times;
        }

        // -------------------------------------------------------------- what follows from the questions

        /** Questions for which several positions are right. Both checks have to say so: it hides a finding. */
        private List<Asked> needSeveral(List<Asked> unclear) {
            List<Asked> shared = unclear.stream().filter(one -> mostly(one, timesReached(one)) && !others(one).isEmpty()).toList();
            List<Boolean> several = all(shared, one -> {
                List<Position> asked = new ArrayList<>(List.of(one.owner()));
                others(one).keySet().forEach(title -> asked.add(chart.position(title)));
                return attempt("Whether some questions need several positions", () -> {
                    for (int i = 0; i < RUNS; i++) {
                        if (!reviewer.needsSeveral(one.question(), asked)) {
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
            List<Optional<Integer>> times = all(forAgents, one -> attempt("Whether some agents' charters contain the answer", () -> {
                int yes = 0;
                for (int i = 0; i < RUNS; i++) {
                    yes += reviewer.hasAnswer(one.question(), one.owner()) ? 1 : 0;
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
                Map<String, Integer> others = others(one);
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
                            one.owner().title(), !mostly(one, timesReached(one)), others, one.runs().size()));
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
                int times = one.runs().size() - timesReached(one);
                if (mostly(one, times) && others(one).isEmpty()) {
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
            Map<String, Long> times = one.runs().stream().filter(trip -> !reached(one, trip))
                    .map(trip -> way.stream().filter(title -> !trip.seen().contains(title)).findFirst().orElse(way.getLast()))
                    .collect(Collectors.groupingBy(title -> title, TreeMap::new, Collectors.counting()));
            return Collections.max(times.entrySet(), Map.Entry.comparingByValue()).getKey();
        }

        private List<Review.PositionResult> results(List<Asked> asked) {
            return tested.stream().map(position -> {
                List<Asked> own = asked.stream().filter(one -> one.owner() == position).toList();
                Set<String> others = new TreeSet<>();
                own.forEach(one -> others.addAll(others(one).keySet()));
                return new Review.PositionResult(position.title(), own.size(), average(own, this::reached),
                        average(own, this::onlyIt), List.copyOf(others));
            }).toList();
        }

        // -------------------------------------------------------------- without an answer, and at the same time

        /** @return empty if the model gave nothing usable; the review then says what wasn't checked */
        private <T> Optional<T> attempt(String what, Supplier<T> work) {
            try {
                return Optional.of(work.get());
            } catch (NoAnswer e) {
                notChecked.add(e.atLimit() ? "Stopped at the limit of %d calls, so some questions were followed less often or not at all."
                        .formatted(metered.used().calls()) : what + ": " + e.getMessage());
                return Optional.empty();
            }
        }

        /** Everything else worked by now. So whatever is wrong, it's this one long request. */
        private List<Finding.DifferentFacts> contradictions(Future<List<Finding.DifferentFacts>> facts) {
            try {
                return get(facts);
            } catch (NoAnswer | ReviewStopped e) {
                notChecked.add("Whether charters contradict each other: " + e.getMessage());
                return List.of();
            }
        }

        private <A, B> List<B> all(List<A> inputs, Job<A, B> job) {
            List<Future<B>> futures = inputs.stream().map(input -> workers.submit(() -> job.run(input))).toList();
            return futures.stream().map(this::get).toList();
        }

        private <B> B get(Future<B> future) {
            try {
                return future.get();
            } catch (ExecutionException e) {
                if (e.getCause() instanceof RuntimeException failure) {
                    throw failure;
                }
                throw new IllegalStateException(e.getCause());
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new ReviewStopped("Interrupted.");
            }
        }
    }

    private interface Check {
        boolean holds(Asked one, Chart.Trip trip);
    }

    private interface Job<A, B> {
        B run(A input);
    }
}
