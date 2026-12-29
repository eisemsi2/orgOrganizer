package com.orgask.orchestration.charters;

import java.util.Collection;
import java.util.Map;
import java.util.SortedMap;
import java.util.TreeMap;

/**
 * A test question, whom it's meant for, and where it went in each run.
 *
 * @param byRun the run's number and what happened; a run without a usable answer is missing
 */
record Asked(String question, Position owner, SortedMap<Integer, Chart.Trip> byRun) {

    Asked(String question, Position owner) {
        this(question, owner, new TreeMap<>());
    }

    Collection<Chart.Trip> runs() {
        return byRun.values();
    }

    /** Whether it got to its position, or to somebody below it. */
    boolean reached(Chart chart, Chart.Trip trip) {
        return trip.ends().stream().anyMatch(title -> chart.inBranch(title, owner.title()));
    }

    /** Whether it got there, and to nobody else. */
    boolean onlyIt(Chart chart, Chart.Trip trip) {
        return reached(chart, trip) && trip.ends().stream().allMatch(title -> chart.inBranch(title, owner.title()));
    }

    int timesReached(Chart chart) {
        return (int) runs().stream().filter(trip -> reached(chart, trip)).count();
    }

    boolean mostly(int times) {
        return 2 * times > runs().size();
    }

    /** Who else got it in most runs, and how often. */
    Map<String, Integer> others(Chart chart) {
        Map<String, Integer> times = new TreeMap<>();
        runs().forEach(trip -> trip.ends().stream().filter(title -> !chart.inBranch(title, owner.title()))
                .forEach(title -> times.merge(title, 1, Integer::sum)));
        times.values().removeIf(count -> !mostly(count));
        return times;
    }
}
