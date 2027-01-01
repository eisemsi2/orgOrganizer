package com.orgask.orchestration.charters;

import com.orgask.orchestration.charters.BeforeAfter.Case;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Consumer;
import java.util.stream.IntStream;

/**
 * Compares charters that somebody edited by hand with the ones before (ADR-0037). Unlike a suggestion, nobody says what an edit
 * is for, so that comes from the two charters.
 */
final class EditTrial {

    private static final int RUNS = CharterReview.RUNS;

    private final Chart before;
    private final Chart now;
    /** In the order of the org. */
    private final List<String> edited;
    private final Work work;

    /** @param before the same org with the old charters */
    EditTrial(Chart before, Chart now, List<String> edited, Work work) {
        this.before = before;
        this.now = now;
        this.edited = edited;
        this.work = work;
    }

    /** @param reviewed the review's questions, with where they go now */
    Edits run(Collection<Asked> reviewed, Consumer<String> progress) {
        progress.accept("Testing what you edited by hand: " + String.join(", ", edited));
        List<String> missingBefore = work.notChecked();
        List<Case> cases = new ArrayList<>();
        Set<String> taken = new HashSet<>();
        for (Asked one : reviewed) {
            taken.add(one.question());
            if (one.runs().stream().anyMatch(trip -> now.read(trip, Set.copyOf(edited)))) {
                cases.add(asked(one.question(), one.owner().title(), false));
            }
        }
        Set<String> fromOldCharters = new HashSet<>();
        boolean allWritten = write(taken, cases, fromOldCharters);
        work.follow(before, cases.stream().map(Case::before).toList(), 0, RUNS);
        List<Edits.Moved> moved = new ArrayList<>();
        Comparison comparison = new BeforeAfter(work, true).run(List.of(new BeforeAfter.Test(before, now, Set.copyOf(edited), cases, allWritten)),
                () -> moved.addAll(whoseTheyAreNow(cases, fromOldCharters))).getFirst();
        return new Edits(edited, comparison, List.copyOf(moved), work.notChecked().stream().filter(missing -> !missingBefore.contains(missing)).toList());
    }

    private Case asked(String question, String title, boolean topic) {
        return new Case(new Asked(question, before.position(title)), new Asked(question, now.position(title)), topic);
    }

    /** @return whether the model wrote all of them */
    private boolean write(Set<String> taken, List<Case> cases, Set<String> fromOldCharters) {
        record Wanted(Position position, Position other, boolean old) {}
        List<Wanted> wanted = new ArrayList<>();
        for (String title : edited) {
            if (now.position(title) != now.top()) {   // questions start there, so none is meant for it
                wanted.add(new Wanted(now.position(title), before.position(title), false));
                wanted.add(new Wanted(before.position(title), now.position(title), true));
            }
        }
        List<Optional<List<String>>> written = work.all(wanted, one -> work.attempt("Some questions about your edits",
                () -> work.reviewer.questionsOnlyIn(one.position(), one.other().charter())));
        for (int i = 0; i < wanted.size(); i++) {
            for (String question : written.get(i).orElse(List.of())) {
                if (taken.add(question)) {
                    cases.add(asked(question, wanted.get(i).position().title(), true));
                    if (wanted.get(i).old()) {
                        fromOldCharters.add(question);
                    }
                }
            }
        }
        return written.stream().allMatch(Optional::isPresent);
    }

    /**
     * A question from an old charter belongs to whoever the charters name now: if refunds are Billing's now, a question about refunds
     * that Support used to get isn't lost. The model has to say that twice, because it hides a loss.
     */
    private List<Edits.Moved> whoseTheyAreNow(List<Case> cases, Set<String> fromOldCharters) {
        List<Case> elsewhere = cases.stream().filter(one -> fromOldCharters.contains(one.after().question()) && !others(one).isEmpty()).toList();
        List<Optional<String>> owners = work.all(elsewhere, one -> work.attempt("Whether some questions belong to another position now",
                () -> others(one).stream().filter(title -> IntStream.range(0, RUNS).allMatch(i -> work.reviewer.belongsToSecond(
                        one.after().question(), one.after().owner(), now.position(title)))).findFirst()).flatMap(owner -> owner));
        List<Edits.Moved> moved = new ArrayList<>();
        for (int i = 0; i < elsewhere.size(); i++) {
            Case one = elsewhere.get(i);
            owners.get(i).ifPresent(owner -> {
                cases.set(cases.indexOf(one), new Case(new Asked(one.before().question(), before.position(owner), one.before().byRun()),
                        new Asked(one.after().question(), now.position(owner), one.after().byRun()), one.topic()));
                moved.add(new Edits.Moved(one.after().question(), owner));
            });
        }
        return moved;
    }

    /**
     * Who else gets it now, the one that gets it most often first. Without the managers above: their charters name what those below
     * them answer, so with them a question is stuck.
     */
    private List<String> others(Case one) {
        String owner = one.after().owner().title();
        Map<String, Integer> times = new TreeMap<>();
        one.after().runs().forEach(trip -> trip.ends().stream().filter(title -> !now.inBranch(title, owner) && !now.inBranch(owner, title))
                .forEach(title -> times.merge(title, 1, Integer::sum)));
        return times.entrySet().stream().sorted(Comparator.comparingInt(entry -> -entry.getValue())).map(Map.Entry::getKey).toList();
    }
}
