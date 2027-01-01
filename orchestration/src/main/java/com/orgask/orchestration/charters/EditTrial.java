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
import java.util.stream.Stream;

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
        List<Edits.Moved> contested = new ArrayList<>();
        Comparison comparison = new BeforeAfter(work, true).run(List.of(new BeforeAfter.Test(before, now, Set.copyOf(edited), cases, allWritten)), () -> {
            cases.removeIf(one -> !involved(one));
            contested.addAll(whatOthersClaimToo(cases, fromOldCharters));
            moved.addAll(whoseTheyAreNow(cases, fromOldCharters));
        }).getFirst();
        return new Edits(edited, comparison, List.copyOf(moved), List.copyOf(contested), work.notChecked().stream().filter(missing -> !missingBefore.contains(missing)).toList());
    }

    /**
     * Every new word in a prompt can send a question that is a close call somewhere else. So it only counts if an edited position is
     * responsible for it, leads the one that is, or gets it before or after.
     */
    private boolean involved(Case one) {
        String owner = one.before().owner().title();
        return edited.stream().anyMatch(title -> now.inBranch(owner, title) || Stream.of(one.before(), one.after())
                .flatMap(asked -> asked.runs().stream()).anyMatch(trip -> trip.seen().contains(title)));
    }

    private Case asked(String question, String title, boolean topic) {
        return new Case(new Asked(question, before.position(title)), new Asked(question, now.position(title)), topic);
    }

    /** @return whether the model wrote all of them */
    private boolean write(Set<String> taken, List<Case> cases, Set<String> fromOldCharters) {
        record Wanted(Position position, Position other, boolean old) {}
        List<Wanted> wanted = new ArrayList<>();
        for (String title : edited) {
            wanted.add(new Wanted(now.position(title), before.position(title), false));
            wanted.add(new Wanted(before.position(title), now.position(title), true));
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
     * If Support takes on refunds but Billing's charter still has them as well, more questions about refunds at Support aren't better. So
     * such a question only speaks for the edit if no charter of those who got it before names it any more.
     */
    private List<Edits.Moved> whatOthersClaimToo(List<Case> cases, Set<String> fromOldCharters) {
        List<Case> fromElsewhere = cases.stream().filter(one -> one.topic() && !fromOldCharters.contains(one.before().question())
                && !others(one.before()).isEmpty()).toList();
        record Found(boolean clear, Optional<String> claims) {}
        List<Found> found = work.all(fromElsewhere, one -> work.attempt("Whether another position answers some questions as well", () ->
                others(one.before()).stream().filter(title -> names(title, one.before().question())).findFirst())
                .map(claims -> new Found(claims.isEmpty(), claims)).orElse(new Found(false, Optional.empty())));
        List<Edits.Moved> contested = new ArrayList<>();
        for (int i = 0; i < fromElsewhere.size(); i++) {
            Case one = fromElsewhere.get(i);
            if (!found.get(i).clear()) {
                cases.set(cases.indexOf(one), new Case(one.before(), one.after(), false));
                found.get(i).claims().ifPresent(title -> contested.add(new Edits.Moved(one.before().question(), title)));
            }
        }
        return contested;
    }

    /** Two of three, because one wrong answer would be enough to call a question lost that isn't, or the other way round. */
    private boolean names(String title, String question) {
        int yes = 0;
        int no = 0;
        while (yes < 2 && no < 2) {
            if (work.reviewer.namesIt(question, now.position(title))) {
                yes++;
            } else {
                no++;
            }
        }
        return yes == 2;
    }

    /**
     * A question from an old charter belongs to whoever the charters name now: if refunds are Billing's now, a question about refunds
     * that Support used to get isn't lost.
     */
    private List<Edits.Moved> whoseTheyAreNow(List<Case> cases, Set<String> fromOldCharters) {
        List<Case> elsewhere = cases.stream().filter(one -> fromOldCharters.contains(one.after().question()) && !others(one.after()).isEmpty()).toList();
        List<Optional<String>> owners = work.all(elsewhere, one -> work.attempt("Whether some questions belong to another position now",
                () -> others(one.after()).stream().filter(title -> names(title, one.after().question())).findFirst())
                .flatMap(owner -> owner));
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
     * Who else gets it, the one that gets it most often first. Without the managers above: their charters name what those below
     * them answer, so with them a question is stuck.
     */
    private List<String> others(Asked one) {
        String owner = one.owner().title();
        Map<String, Integer> times = new TreeMap<>();
        one.runs().forEach(trip -> trip.ends().stream().filter(title -> !now.inBranch(title, owner) && !now.inBranch(owner, title))
                .forEach(title -> times.merge(title, 1, Integer::sum)));
        return times.entrySet().stream().sorted(Comparator.comparingInt(entry -> -entry.getValue())).map(Map.Entry::getKey).toList();
    }
}
