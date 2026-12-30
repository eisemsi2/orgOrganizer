package com.orgask.orchestration.charters;

import com.orgask.core.Charter;
import com.orgask.llm.LlmClient;
import com.orgask.orchestration.charters.Suggestions.Change;
import java.time.Duration;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.function.Consumer;
import java.util.stream.Collectors;

/**
 * Adds what a person answered to the charter of the agent that couldn't (ADR-0031). It's written down word for word, with its
 * question: "Only in the lab" says nothing without it. A model only says whether the charter has the answer now.
 */
public final class Facts {

    private static final int AT_ONCE = 16;
    private static final int RUNS = CharterReview.RUNS;
    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("d MMMM uuuu", Locale.ENGLISH);

    private final LlmClient client;
    private final String model;
    private final Position top;
    private final Duration pause;

    /** A question that reached the agent of {@code title}, and what a person answers; blank if nothing. */
    public record Told(String title, String question, String answer) {

        public Told {
            title = Reviewer.clean(title);
            question = Reviewer.clean(question);
            answer = Reviewer.clean(answer);
        }
    }

    /**
     * @param changes    the charters with the answers, in the order in which they were asked for
     * @param checked    how many questions were asked again
     * @param without    those of them that the new charter still doesn't always answer
     * @param notChecked what is missing from the check, in words
     */
    public record Added(List<Change> changes, int checked, List<Told> without, List<String> notChecked, Usage used) {

        /** What to write into the org file, by title. */
        public Map<String, Charter> charters() {
            return changes.stream().collect(Collectors.toMap(Change::title, Change::after));
        }
    }

    /** @param model checks the answers, the same one that reviews the charters */
    public Facts(LlmClient client, String model, Position top) {
        this(client, model, top, Duration.ofSeconds(5));
    }

    /** @param pause before a call that failed is tried again; twice as long each time */
    Facts(LlmClient client, String model, Position top, Duration pause) {
        this.client = client;
        this.model = model;
        this.top = top;
        this.pause = pause;
    }

    /** The questions that reached an agent whose charter has no answer, still without one. */
    public static List<Told> missing(Review review) {
        return review.findings().stream().filter(Finding.AgentCannotAnswer.class::isInstance).map(Finding.AgentCannotAnswer.class::cast)
                .flatMap(finding -> finding.questions().stream().map(question -> new Told(finding.title(), question, ""))).toList();
    }

    /**
     * @param today the day on which the answers are true
     * @throws ReviewStopped if a position is gone, or the provider can't be used
     */
    public Added add(List<Told> told, LocalDate today, Consumer<String> progress) {
        List<Told> answered = told.stream().filter(one -> !one.answer().isEmpty()).toList();
        Map<Position, List<String>> facts = new LinkedHashMap<>();
        for (Told one : answered) {
            facts.computeIfAbsent(position(one.title()), position -> new ArrayList<>()).add(one.question() + " " + one.answer());
        }
        Map<String, Position> after = new LinkedHashMap<>();
        List<Change> changes = new ArrayList<>();
        facts.forEach((position, some) -> {
            Charter before = position.charter();
            Charter now = new Charter(before.answers(), before.leavesToOthers(), dated(before.knows(), some, today));
            changes.add(new Change(position.title(), before, now));
            after.put(Reviewer.clean(position.title()), position.withCharters(Map.of(position.title(), now)));
        });
        return Work.with(client, model, 3 * RUNS * answered.size(), AT_ONCE, pause, progress, work -> {
            List<Optional<Boolean>> has = work.all(answered, one -> work.attempt("Whether \"%s\" can be answered now".formatted(one.question()), () -> {
                for (int i = 0; i < RUNS; i++) {
                    if (!work.reviewer.hasAnswer(one.question(), after.get(one.title()))) {
                        return false;
                    }
                }
                return true;
            }));
            List<Told> without = new ArrayList<>();
            for (int i = 0; i < answered.size(); i++) {
                if (has.get(i).equals(Optional.of(false))) {
                    without.add(answered.get(i));
                }
            }
            return new Added(changes, (int) has.stream().filter(Optional::isPresent).count(), without, work.notChecked(), work.used());
        });
    }

    /** {@code knows} with these facts below it. What is already there for the same day shares its date. */
    static Optional<String> dated(Optional<String> knows, List<String> facts, LocalDate today) {
        if (facts.isEmpty()) {
            return knows;
        }
        String day = "As of %s:".formatted(DAY.format(today));
        boolean known = knows.stream().flatMap(String::lines).map(String::strip).filter(line -> line.matches("As of .*:"))
                .reduce((one, later) -> later).filter(day::equals).isPresent();
        return Optional.of(knows.map(text -> text + "\n").orElse("") + (known ? "" : day + "\n") + String.join("\n", facts));
    }

    private Position position(String title) {
        return all(top).stream().filter(position -> Reviewer.clean(position.title()).equals(title)).findFirst()
                .orElseThrow(() -> new ReviewStopped("The file has changed: it has no position %s any more.".formatted(title)));
    }

    private static List<Position> all(Position at) {
        List<Position> all = new ArrayList<>(List.of(at));
        at.reports().forEach(report -> all.addAll(all(report)));
        return all;
    }
}
