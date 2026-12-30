package com.orgask.orchestration.charters;

import com.orgask.graph.BindingKind;
import com.orgask.llm.LlmClient;
import com.orgask.orchestration.charters.Preview.Does;
import com.orgask.orchestration.charters.Preview.Gap;
import com.orgask.orchestration.charters.Preview.Outcome;
import com.orgask.orchestration.charters.Preview.Stop;
import com.orgask.orchestration.routing.RoutingDecision;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Consumer;

/**
 * Where one question would go (FR-B11), with the router that real questions get. It takes several runs, because the same question
 * can go another way the next time. Nobody is asked.
 */
public final class RoutePreview {

    /** As many as the review takes for a question that isn't clear (ADR-0028). */
    static final int RUNS = 5;

    private final LlmClient client;
    private final String model;
    private final Chart chart;
    private final Duration pause;

    public RoutePreview(LlmClient client, String model, Position top, int maxDepth, int maxFanOut) {
        this(client, model, top, maxDepth, maxFanOut, Duration.ofSeconds(1));
    }

    RoutePreview(LlmClient client, String model, Position top, int maxDepth, int maxFanOut, Duration pause) {
        this.client = client;
        this.model = model;
        this.chart = new Chart(top, maxDepth, maxFanOut);
        this.pause = pause;
    }

    /** @throws ReviewStopped if there is no question or nowhere to go, or the provider can't be used */
    public Preview run(String typed, Consumer<String> progress) {
        String question = typed.strip();
        if (question.isEmpty()) {
            throw new ReviewStopped("There is no question.");
        }
        if (question.length() > RoutingDecision.MAX_QUESTION_LENGTH) {
            throw new ReviewStopped("A question can have %,d characters at most.".formatted(RoutingDecision.MAX_QUESTION_LENGTH));
        }
        if (chart.top().reports().isEmpty()) {
            throw new ReviewStopped("There is only one position, so a question can't go anywhere else.");
        }
        int managers = (int) chart.all().stream().filter(position -> !position.reports().isEmpty()).count();
        progress.accept("Following your question through the org, %d times".formatted(RUNS));
        return Work.with(client, model, RUNS * managers, RUNS, pause, progress, work -> {
            Asked asked = new Asked(question, chart.top());
            work.follow(chart, List.of(asked), 0, RUNS);
            List<Chart.Trip> trips = List.copyOf(asked.runs());
            List<Outcome> outcomes = outcomes(trips);
            return new Preview(question, trips.size(), stops(trips, outcomes.getFirst()), outcomes, gaps(trips), work.used());
        });
    }

    private List<Outcome> outcomes(List<Chart.Trip> trips) {
        List<String> order = chart.all().stream().map(Position::title).toList();
        Map<List<String>, Integer> times = new LinkedHashMap<>();
        trips.forEach(trip -> times.merge(asked(trip), 1, Integer::sum));
        // Equally frequent ones in the order of the org, and nobody at the end
        return times.entrySet().stream().map(entry -> new Outcome(entry.getKey(), entry.getValue()))
                .sorted(Comparator.comparingInt((Outcome outcome) -> -outcome.times())
                        .thenComparingInt(outcome -> outcome.asked().isEmpty() ? order.size() : order.indexOf(outcome.asked().getFirst()))
                        .thenComparing(outcome -> outcome.asked().toString())).toList();
    }

    /** Whoever would really be asked, in the order of the org. */
    private List<String> asked(Chart.Trip trip) {
        return chart.all().stream().filter(position -> trip.ends().contains(position.title()))
                .filter(position -> !does(position, trip).equals(Optional.of(Does.NOBODY_THERE))).map(Position::title).toList();
    }

    private List<Stop> stops(List<Chart.Trip> trips, Outcome most) {
        Chart.Trip usual = trips.stream().filter(trip -> asked(trip).equals(most.asked())).findFirst().orElseThrow();
        List<Stop> stops = new ArrayList<>();
        for (Position position : chart.all()) {
            List<Chart.Trip> here = trips.stream().filter(trip -> trip.seen().contains(position.title())).toList();
            if (!here.isEmpty()) {
                Map<Does, Integer> does = new EnumMap<>(Does.class);
                here.forEach(trip -> does(position, trip).ifPresent(one -> does.merge(one, 1, Integer::sum)));
                stops.add(new Stop(position.title(), chart.above(position.title()).size(), here.size(), does,
                        Optional.ofNullable(usual.decisions().get(position.title())).map(RoutingDecision::reason)));
            }
        }
        return stops;
    }

    private static Optional<Does> does(Position position, Chart.Trip trip) {
        return switch (trip.decisions().get(position.title())) {
            case RoutingDecision.Delegate delegate -> Optional.empty();
            case RoutingDecision.Decline decline -> Optional.of(Does.TURNS_IT_DOWN);
            // It answers itself, by choice or because there is nobody else to pass it on to
            case null, default -> Optional.of(position.answeredBy() == BindingKind.AGENT ? Does.AGENT_ANSWERS
                    : !position.held() ? Does.NOBODY_THERE
                    : position.answeredBy() == BindingKind.HYBRID ? Does.AGENT_DRAFTS : Does.HOLDER_IS_ASKED);
        };
    }

    private static Map<Gap, Integer> gaps(List<Chart.Trip> trips) {
        Map<Gap, Integer> times = new LinkedHashMap<>();
        for (Chart.Trip trip : trips) {
            Set<Gap> gaps = new LinkedHashSet<>();
            trip.decisions().forEach((title, decision) -> {
                if (decision instanceof RoutingDecision.Delegate delegate) {
                    delegate.notAsked().forEach(part -> gaps.add(new Gap(title, false, part.strip())));
                }
            });
            trip.limited().forEach((title, told) -> gaps.add(new Gap(title, true, told)));
            gaps.forEach(gap -> times.merge(gap, 1, Integer::sum));
        }
        return times;
    }
}
