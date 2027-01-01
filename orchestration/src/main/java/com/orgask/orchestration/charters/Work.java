package com.orgask.orchestration.charters;

import com.orgask.llm.LlmClient;
import com.orgask.llm.LlmRequest;
import com.orgask.llm.LlmResult;
import com.orgask.llm.TokenUsage;
import com.orgask.orchestration.routing.LlmRouter;
import com.orgask.orchestration.routing.Router;
import com.orgask.orchestration.routing.RuleBasedRouter;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;

/** Many model calls at the same time, on one budget. One without a usable answer loses only itself. */
final class Work {

    final Reviewer reviewer;
    final Suggester suggester;
    private final MeteredClient metered;
    private final String model;
    private final ExecutorService workers;
    private final Usage before;
    private volatile boolean atLimit;
    private final AtomicInteger unanswered = new AtomicInteger();
    private final Set<String> notChecked = Collections.synchronizedSet(new LinkedHashSet<>());
    private final Map<Call, LlmResult> routed = new ConcurrentHashMap<>();

    private record Call(int run, LlmRequest request) {}

    private record Job(Chart chart, Asked asked, int run) {}

    private Work(MeteredClient metered, String model, ExecutorService workers, Usage before) {
        this.reviewer = new Reviewer(metered, model);
        this.suggester = new Suggester(metered, model);
        this.metered = metered;
        this.model = model;
        this.workers = workers;
        this.before = before;
    }

    /** @param pause before a call that failed is tried again; twice as long each time */
    static <T> T with(LlmClient client, String model, int mostCalls, int atOnce, Duration pause, Consumer<String> progress,
            Function<Work, T> job) {
        return with(client, model, mostCalls, atOnce, pause, progress, new Usage(0, TokenUsage.NONE), job);
    }

    /** @param before what was used in an earlier process; it counts towards {@code mostCalls} */
    static <T> T with(LlmClient client, String model, int mostCalls, int atOnce, Duration pause, Consumer<String> progress, Usage before,
            Function<Work, T> job) {
        ExecutorService workers = Executors.newFixedThreadPool(atOnce);
        try {
            return job.apply(new Work(new MeteredClient(client, Math.max(0, mostCalls - before.calls()), atOnce, pause, progress), model,
                    workers, before));
        } finally {
            workers.shutdownNow();
        }
    }

    /** @throws NoAnswer if the model never gives one that can be read */
    Map<String, Object> ask(LlmRequest request) {
        return metered.ask(request).json();
    }

    Usage used() {
        return before.plus(metered.used());
    }

    /** Whether something is missing because no more calls were allowed. */
    boolean atLimit() {
        return atLimit;
    }

    /** How many answers are missing so far. Unlike {@link #notChecked()}, it also counts what was missing before for the same reason. */
    int unanswered() {
        return unanswered.get();
    }

    /** What is missing from the result, in words. */
    List<String> notChecked() {
        synchronized (notChecked) {
            return List.copyOf(notChecked);
        }
    }

    /** Routes every question in the runs {@code from} to {@code to} (exclusive). */
    void follow(Chart chart, Collection<Asked> questions, int from, int to) {
        follow(Map.of(chart, questions), from, to);
    }

    void follow(Map<Chart, ? extends Collection<Asked>> questions, int from, int to) {
        List<Job> jobs = new ArrayList<>();
        for (int run = from; run < to; run++) {
            int number = run;
            questions.forEach((chart, some) -> some.forEach(asked -> jobs.add(new Job(chart, asked, number))));
        }
        List<Optional<Chart.Trip>> trips = all(jobs, job -> attempt("Where some questions go",
                () -> job.chart().follow(router(job.run()), job.asked().question())));
        for (int i = 0; i < jobs.size(); i++) {
            Job job = jobs.get(i);
            trips.get(i).ifPresent(trip -> job.asked().byRun().put(job.run(), trip));
        }
    }

    /**
     * The product's router. A call that is exactly the same in the same run gets the same answer, so whatever differs
     * between two charts comes from their charters.
     */
    private Router router(int run) {
        LlmClient remembering = request -> {
            Call call = new Call(run, request);
            LlmResult known = routed.get(call);
            if (known == null) {
                LlmResult result = metered.complete(request);
                known = Optional.ofNullable(routed.putIfAbsent(call, result)).orElse(result);
            }
            return known;
        };
        return new LlmRouter(remembering, model, new RuleBasedRouter());
    }

    /** @return empty if the model gave nothing usable; {@link #notChecked()} then says what is missing */
    <T> Optional<T> attempt(String what, Supplier<T> work) {
        try {
            return Optional.of(work.get());
        } catch (NoAnswer e) {
            unanswered.incrementAndGet();
            if (e.atLimit()) {
                atLimit = true;
            }
            missing(e.atLimit() ? "Stopped at the limit of %d calls, so some questions were followed less often or not at all."
                    .formatted(used().calls()) : what + ": " + e.getMessage());
            return Optional.empty();
        }
    }

    void missing(String what) {
        notChecked.add(what);
    }

    <T> Future<T> start(Supplier<T> work) {
        return workers.submit(work::get);
    }

    /** Must not be called from within a job: the jobs would wait for free workers that wait for them. */
    <A, B> List<B> all(List<A> inputs, Function<A, B> job) {
        List<Future<B>> futures = inputs.stream().map(input -> start(() -> job.apply(input))).toList();
        return futures.stream().map(Work::get).toList();
    }

    static <T> T get(Future<T> future) {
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
