package com.orgask.orchestration.charters;

import com.orgask.graph.GraphNode;
import com.orgask.graph.NodeBinding;
import com.orgask.orchestration.routing.Routed;
import com.orgask.orchestration.routing.Router;
import com.orgask.orchestration.routing.RoutingContext;
import com.orgask.orchestration.routing.RoutingDecision;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;

/** The org under review, and the way a question takes through it. */
final class Chart {

    private static final UUID GRAPH = id("the org under review");
    private static final UUID HOLDER = id("whoever holds a position");
    private static final UUID SOMEONE_ELSE = id("someone else");

    private final Position top;
    private final int maxDepth;
    private final int maxFanOut;
    /** By title, in the order of the org. */
    private final Map<String, Position> positions = new LinkedHashMap<>();
    private final Map<String, String> parents = new HashMap<>();
    private final Map<UUID, String> titles = new HashMap<>();

    Chart(Position top, int maxDepth, int maxFanOut) {
        this.top = top;
        this.maxDepth = maxDepth;
        this.maxFanOut = maxFanOut;
        add(top);
    }

    private void add(Position position) {
        if (positions.put(position.title(), position) != null) {
            throw new IllegalArgumentException("two positions are called " + position.title());
        }
        titles.put(id(position.title()), position.title());
        for (Position report : position.reports()) {
            parents.put(report.title(), position.title());
            add(report);
        }
    }

    Position top() {
        return top;
    }

    List<Position> all() {
        return List.copyOf(positions.values());
    }

    Position position(String title) {
        return positions.get(title);
    }

    /** The positions a question passes on its way down to {@code title}, from the top, without {@code title} itself. */
    List<Position> above(String title) {
        List<Position> above = new ArrayList<>();
        for (String t = parents.get(title); t != null; t = parents.get(t)) {
            above.addFirst(positions.get(t));
        }
        return above;
    }

    /** Whether a question asked at the top can get as far as {@code title}. */
    boolean reachable(String title) {
        return above(title).size() <= maxDepth;
    }

    /** Whether {@code title} is {@code manager} or somewhere below. */
    boolean inBranch(String title, String manager) {
        for (String t = title; t != null; t = parents.get(t)) {
            if (t.equals(manager)) {
                return true;
            }
        }
        return false;
    }

    /** Whether somebody who decided about this question read one of these charters. */
    boolean read(Trip trip, Set<String> charters) {
        return trip.seen().stream().map(positions::get).filter(position -> !position.reports().isEmpty())
                .anyMatch(position -> charters.contains(position.title())
                        || position.reports().stream().anyMatch(report -> charters.contains(report.title())));
    }

    /**
     * The way of one question.
     *
     * @param seen everybody it was passed to
     * @param ends who would be asked to answer it
     * @param decisions what the router chose, by title; without those who had no choice
     * @param limited   what the asker would be told about reports that the fan-out limit left out, by title (ADR-0024)
     */
    record Trip(Set<String> seen, Set<String> ends, Map<String, RoutingDecision> decisions, Map<String, String> limited) {}

    /** Where {@code question}, asked at the top, would go. Nobody is asked. */
    Trip follow(Router router, String question) {
        Trip trip = new Trip(new TreeSet<>(), new TreeSet<>(), new LinkedHashMap<>(), new LinkedHashMap<>());
        follow(router, question, top, question, 0, trip);
        return trip;
    }

    private void follow(Router router, String original, Position at, String question, int depth, Trip trip) {
        trip.seen().add(at.title());
        if (at.reports().isEmpty() || depth >= maxDepth) {
            trip.ends().add(at.title());   // no choice left: whoever answers here gets it
            return;
        }
        RoutingContext context = context(original, at, question, depth);
        Routed routed = router.route(context);
        trip.decisions().put(at.title(), routed.decision());
        switch (routed.decision()) {
            case RoutingDecision.Delegate delegate -> {
                context.leftOut(delegate.targets()).ifPresent(told -> trip.limited().put(at.title(), told));
                delegate.targets().forEach(target ->
                        follow(router, original, positions.get(titles.get(target.nodeId())), target.question(), depth + 1, trip));
            }
            case RoutingDecision.AskHuman human -> trip.ends().add(at.title());
            case RoutingDecision.AnswerWithAgent agent -> trip.ends().add(at.title());
            case RoutingDecision.Decline decline -> { }
        }
    }

    /**
     * What the router sees when a real question arrives. The person at the top is the one who asks, so they can't be asked
     * themselves. Everybody else can, even if they hold several positions: the charters are under review, not the people.
     */
    private RoutingContext context(String original, Position at, String question, int depth) {
        Map<UUID, String> charters = new HashMap<>();
        charters.put(id(at.title()), at.charter().summary());
        at.reports().forEach(report -> charters.put(id(report.title()), report.charter().summary()));
        return new RoutingContext(question, original, node(at),
                new NodeBinding(at.answeredBy(), 0, Optional.empty(), Optional.empty(), Optional.empty()),
                at.held() ? Optional.of(HOLDER) : Optional.empty(), at.reports().stream().map(this::node).toList(), depth,
                maxDepth, maxFanOut, at == top ? HOLDER : SOMEONE_ELSE, charters);
    }

    private GraphNode node(Position position) {
        String parent = parents.get(position.title());
        return new GraphNode(id(position.title()), GRAPH, parent == null ? null : id(parent), position.title(), true);
    }

    private static UUID id(String title) {
        return UUID.nameUUIDFromBytes(title.getBytes(StandardCharsets.UTF_8));
    }
}
