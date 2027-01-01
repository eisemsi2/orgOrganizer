package com.orgask.setup;

import com.orgask.core.Charter;
import com.orgask.setup.CharterChange.How;
import com.orgask.setup.CharterChange.Tests;
import com.orgask.setup.OrgFileException.Mistake;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Stream;

/** Every change to the charters of an org file, the oldest first (ADR-0034). */
public record CharterHistory(List<CharterChange> changes) {

    public static final CharterHistory EMPTY = new CharterHistory(List.of());

    /** One start of the command. Everything that the assistant does in it is one change. */
    public record Run(OffsetDateTime at, String who) {}

    /**
     * @param charters what has to change in the file
     * @param stay     positions that came later, so they keep their charter
     * @param erased   positions whose charter from then was erased, so they keep the one they have
     * @param gone     positions that had a charter then and aren't in the file any more
     */
    public record Restored(CharterHistory history, Map<String, Charter> charters, List<String> stay, List<String> erased, List<String> gone) {}

    /**
     * Edits by hand that haven't been compared with what was there before (ADR-0037).
     *
     * @param since  the change before the first of them
     * @param newest the newest of them
     * @param before the charters after change {@code since}, of those positions that have another one now
     */
    public record Untested(int since, int newest, Map<String, Charter> before) {}

    /** @throws OrgFileException if the numbers aren't 1, 2, 3, ... */
    public CharterHistory {
        changes = List.copyOf(changes);
        for (int i = 0; i < changes.size(); i++) {
            if (changes.get(i).number() != i + 1) {
                throw new OrgFileException(List.of(new Mistake(i + 1, "change %d is expected here, but it says %d".formatted(i + 1, changes.get(i).number()))));
            }
        }
    }

    public Map<String, Charter> latest() {
        return after(changes.size());
    }

    /**
     * All charters as they were after this change, or {@link CharterChange#ERASED}.
     *
     * @throws IndexOutOfBoundsException if there is no such change
     */
    public Map<String, Charter> after(int number) {
        Map<String, Charter> charters = new LinkedHashMap<>();
        for (CharterChange change : changes.subList(0, number)) {
            change.charters().forEach((title, charter) -> charter.ifPresentOrElse(some -> charters.put(title, some), () -> charters.remove(title)));
        }
        return charters;
    }

    public boolean has(int number) {
        return number >= 1 && number <= changes.size();
    }

    /**
     * The change that this charter comes from: the newest one that touched the position.
     *
     * @return empty if that change left another charter behind
     */
    public Optional<CharterChange> origin(String title, Charter charter) {
        return changes.reversed().stream().filter(change -> change.charters().containsKey(title)).findFirst()
                .filter(change -> change.charters().get(title).equals(Optional.of(charter)));
    }

    /** What is left when everything that says these words is emptied, for good (ADR-0036). */
    public CharterHistory without(Words words) {
        return new CharterHistory(changes.stream().map(change -> change.without(words)).toList());
    }

    /** @param now the charters in the file; what the history doesn't know yet was edited by hand */
    public CharterHistory withEdits(Map<String, Charter> now, Run run) {
        Map<String, Optional<Charter>> different = different(latest(), now);
        return different.isEmpty() ? this : and(new CharterChange(changes.size() + 1, run.at(), run.who(), How.HAND,
                List.of(changes.isEmpty() ? "first version" : "edited by hand"), different, List.of()));
    }

    /** @param now the charters after the assistant has changed some */
    public CharterHistory withAssistant(Map<String, Charter> now, Run run, List<String> why, List<Tests> tests) {
        if (different(latest(), now).isEmpty()) {
            return this;
        }
        CharterChange last = changes.isEmpty() ? null : changes.getLast();
        if (last == null || last.how() != How.ASSISTANT || !last.at().isEqual(run.at())) {
            return and(new CharterChange(changes.size() + 1, run.at(), run.who(), How.ASSISTANT, why, different(latest(), now), tests));
        }
        // The run goes on, so it's still the same change
        CharterHistory before = new CharterHistory(changes.subList(0, changes.size() - 1));
        return before.and(new CharterChange(last.number(), last.at(), last.who(), How.ASSISTANT, Stream.concat(last.why().stream(), why.stream()).toList(),
                different(before.latest(), now), Stream.concat(last.tests().stream().map(Tests::butChartersChangedLater), tests.stream()).toList()));
    }

    /** A review measures the charters as they are, so it belongs to the change that made them. The first one counts. */
    public CharterHistory withReview(Tests review) {
        if (changes.isEmpty() || !changes.getLast().tests().stream().allMatch(tests -> tests.about().equals(Tests.EARLIER_REVIEW))) {
            return this;
        }
        return new CharterHistory(changes.subList(0, changes.size() - 1)).and(changes.getLast().and(review));
    }

    /**
     * A charter that somebody took out, so that a new one gets written, isn't compared with the new one: before that run nobody could say
     * that the old one would go to the model.
     *
     * @return empty if there is none, or nothing to compare it with
     */
    public Optional<Untested> untested() {
        int since = changes.size();
        int newest = 0;
        for (int number = changes.size(); number > 1; number--) {
            CharterChange change = changes.get(number - 1);
            boolean byHand = change.how() == How.HAND;
            if (byHand && change.tests().stream().anyMatch(tests -> tests.verdict().isPresent())) {
                break;   // tested, together with the edits before it
            }
            if (byHand) {
                since = number - 1;
                newest = Math.max(newest, number);
            } else if (!onlyFirstCharters(number)) {
                break;
            }
        }
        Map<String, Charter> now = latest();
        Map<String, Charter> before = after(since);
        changes.subList(since, changes.size()).forEach(change -> change.charters().forEach((title, charter) -> {
            if (charter.isEmpty()) {
                before.remove(title);
            }
        }));
        before.entrySet().removeIf(then -> !hasCharter(then.getValue()) || !now.containsKey(then.getKey()) || now.get(then.getKey()).equals(then.getValue()));
        return before.isEmpty() ? Optional.empty() : Optional.of(new Untested(since, newest, before));
    }

    /** They are there before and after an edit alike, so they don't get into the comparison. */
    private boolean onlyFirstCharters(int number) {
        Map<String, Charter> before = after(number - 1);
        return changes.get(number - 1).charters().keySet().stream().noneMatch(before::containsKey);
    }

    /** @param number of the change whose charters were compared with earlier ones */
    public CharterHistory withComparison(int number, Tests tests) {
        return new CharterHistory(changes.stream().map(change -> change.number() == number ? change.and(tests) : change).toList());
    }

    /**
     * Brings back the charters as they were after a change, but no positions. What was edited by hand since is recorded first.
     *
     * @param number of a change that it {@link #has}
     * @param now    the charters in the file, also the empty ones
     */
    public Restored restore(int number, Map<String, Charter> now, Run run) {
        CharterHistory known = withEdits(now, run);
        Map<String, Charter> then = after(number);
        Map<String, Charter> target = new LinkedHashMap<>(now);
        List<String> erased = now.keySet().stream().filter(title -> CharterChange.ERASED.equals(then.get(title))).toList();
        target.replaceAll((title, charter) -> erased.contains(title) ? charter : then.getOrDefault(title, charter));
        Map<String, Charter> back = new LinkedHashMap<>();
        different(known.latest(), target).forEach((title, charter) -> back.put(title, charter.orElseThrow()));
        CharterHistory after = back.isEmpty() ? known : known.and(new CharterChange(known.changes().size() + 1, run.at(), run.who(), How.RESTORE,
                List.of("back to change " + number), different(known.latest(), target), List.of()));
        return new Restored(after, back, now.keySet().stream().filter(title -> hasCharter(now.get(title)) && !then.containsKey(title)).toList(), erased,
                then.keySet().stream().filter(title -> !now.containsKey(title)).toList());
    }

    private CharterHistory and(CharterChange change) {
        return new CharterHistory(Stream.concat(changes.stream(), Stream.of(change)).toList());
    }

    /** New and changed ones as they are now, in the order of the file, and then those that are gone. */
    private static Map<String, Optional<Charter>> different(Map<String, Charter> before, Map<String, Charter> now) {
        Map<String, Optional<Charter>> different = new LinkedHashMap<>();
        now.forEach((title, charter) -> {
            if (hasCharter(charter) && !charter.equals(before.get(title))) {
                different.put(title, Optional.of(charter));
            }
        });
        List<String> gone = new ArrayList<>(before.keySet());
        gone.removeIf(title -> now.containsKey(title) && hasCharter(now.get(title)));
        gone.forEach(title -> different.put(title, Optional.empty()));
        return different;
    }

    /** Facts alone are worth keeping, too. */
    private static boolean hasCharter(Charter charter) {
        return !charter.equals(CharterChange.ERASED);
    }
}
