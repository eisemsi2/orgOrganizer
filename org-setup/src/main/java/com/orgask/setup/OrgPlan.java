package com.orgask.setup;

import com.orgask.setup.OrgFile.AnsweredBy;
import com.orgask.setup.OrgFile.Person;
import com.orgask.setup.OrgFile.Position;
import com.orgask.setup.OrgFileException.Mistake;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * What has to change so that the database says what the file says (ADR-0027 §4–6), in an order in which it can be applied:
 * people, the model, positions from the top down, and last whatever goes.
 *
 * @param notes what stays although the file doesn't mention it
 */
record OrgPlan(List<Change> changes, List<String> notes) {

    /** @throws OrgFileException if the file doesn't fit what is there */
    static OrgPlan of(OrgFile file, CurrentOrg now) {
        Planner planner = new Planner(file, now);
        planner.plan();
        if (!planner.mistakes.isEmpty()) {
            throw new OrgFileException(planner.mistakes);
        }
        return new OrgPlan(List.copyOf(planner.changes), List.copyOf(planner.notes));
    }

    private static final class Planner {

        private final OrgFile file;
        private final CurrentOrg now;
        private final List<Change> changes = new ArrayList<>();
        private final List<String> notes = new ArrayList<>();
        private final List<Mistake> mistakes = new ArrayList<>();
        /** The emails that people in the file have, by the ones they had. */
        private final Map<String, String> newEmails = new HashMap<>();
        private final Set<String> titlesInFile = new HashSet<>();
        private final Set<UUID> staying = new HashSet<>();

        Planner(OrgFile file, CurrentOrg now) {
            this.file = file;
            this.now = now;
        }

        void plan() {
            if (now.company().isEmpty()) {
                changes.add(new Change.NewCompany(file.company()));
            } else if (!now.company().get().equals(file.company())) {
                changes.add(new Change.CompanyRenamed(now.company().get(), file.company()));
            }
            people();
            model();
            collectTitles(file.top());
            if (now.positions().size() != now.positions().stream().map(p -> key(p.title())).distinct().count()) {
                ambiguousTitles();
                return;
            }
            position(file.top(), Optional.empty(), Optional.empty());
            now.positions().stream().filter(p -> !staying.contains(p.id()))
                    .map(p -> new Change.PositionRemoved(p.id(), p.title(), p.delegates(), p.planned())).forEach(changes::add);
            now.people().stream().filter(p -> p.active() && !staying.contains(p.id()))
                    .map(Change.PersonLeaves::new).forEach(changes::add);
        }

        private void people() {
            Map<String, CurrentOrg.Person> known = now.people().stream()
                    .collect(Collectors.toMap(p -> key(p.email()), p -> p));
            Set<String> inFile = file.people().stream().map(Person::email).collect(Collectors.toSet());
            for (Person person : file.people()) {
                CurrentOrg.Person current = known.get(person.email());
                if (current == null && person.formerly().isPresent() && now.company().isPresent()) {
                    String before = person.formerly().get();
                    current = known.get(before);
                    if (inFile.contains(before)) {
                        mistake(person.line(), before + " is still in the file, so " + person.name() + " can't have had it");
                    } else if (current == null) {
                        mistake(person.line(), "there is nobody with the email " + before + ". If " + person.name()
                                + " is new, leave out 'formerly'");
                    } else if (staying.contains(current.id())) {
                        mistake(person.line(), "someone else already says 'formerly: " + before
                                + "', and only one can have had it");
                    }
                } else if (current != null && person.formerly().isPresent()) {
                    String before = person.formerly().get();
                    CurrentOrg.Person other = known.get(before);
                    // Somebody who already left can have had it: then the rename is long done.
                    if (other != null && other.active() && other != current && !inFile.contains(before)) {
                        bothThere(person.line(), person.email(), before, "then leaves");
                    }
                }
                if (current == null) {
                    changes.add(new Change.NewPerson(person));
                    continue;
                }
                staying.add(current.id());
                newEmails.put(key(current.email()), person.email());
                if (!current.active() || !current.name().equals(person.name()) || current.admin() != person.admin()
                        || !key(current.email()).equals(person.email())) {
                    changes.add(new Change.PersonChanged(current, person));
                }
            }
        }

        private void model() {
            if (file.model().isEmpty()) {
                now.models().forEach(m -> notes.add("The file has no 'model', so the one at " + m.model().url() + " stays."));
            } else if (now.models().size() > 1) {
                mistake(0, "the database has " + now.models().size()
                        + " models, and a file describes only one: leave out 'model'");
            } else if (now.models().isEmpty()) {
                changes.add(new Change.NewModel(file.model().get()));
            } else {
                CurrentOrg.Model current = now.models().getFirst();
                if (!current.model().equals(file.model().get()) || !current.apiStyle().equals(CurrentOrg.Model.API_STYLE)) {
                    changes.add(new Change.ModelChanged(current, file.model().get()));
                }
            }
        }

        private boolean agentsHaveAModel() {
            return file.model().map(m -> m.agents().isPresent())
                    .orElseGet(() -> now.models().stream().anyMatch(m -> m.model().agents().isPresent()));
        }

        private void collectTitles(Position position) {
            titlesInFile.add(key(position.title()));
            position.reports().forEach(this::collectTitles);
        }

        /** Without unique titles, nothing says which of the two a line in the file means. */
        private void ambiguousTitles() {
            Set<String> seen = new HashSet<>();
            Set<String> twice = now.positions().stream().map(p -> key(p.title())).filter(t -> !seen.add(t))
                    .collect(Collectors.toSet());
            now.positions().stream().filter(p -> twice.remove(key(p.title())))
                    .forEach(p -> mistake(0, "the database has more than one position called " + p.title()
                            + ": rename one of them first"));
        }

        /** @param aboveNow the position above as it is in the database; empty if it's new */
        private void position(Position position, Optional<Position> above, Optional<CurrentOrg.Position> aboveNow) {
            if (position.answeredBy() != AnsweredBy.PERSON && !agentsHaveAModel()) {
                mistake(position.line(), position.title() + " is answered by an agent, but no model says 'agents'");
            }
            Optional<CurrentOrg.Position> current = find(position);
            if (above.isEmpty()) {
                now.positions().stream().filter(p -> p.parent().isEmpty() && !current.equals(Optional.of(p))).findFirst()
                        .ifPresent(top -> mistake(position.line(), "the top position is " + top.title()
                                + ". It can't be replaced, only renamed: add 'formerly: " + top.title() + "'"));
            }
            if (current.isPresent()) {
                staying.add(current.get().id());
                compare(position, current.get(), above, aboveNow);
            } else {
                changes.add(new Change.NewPosition(position, above.map(Position::title)));
            }
            position.reports().forEach(report -> position(report, Optional.of(position), current));
        }

        private Optional<CurrentOrg.Position> find(Position position) {
            Optional<CurrentOrg.Position> current = byTitle(position.title());
            if (position.formerly().isEmpty() || now.company().isEmpty()) {
                return current;
            }
            String before = position.formerly().get();
            Optional<CurrentOrg.Position> former = byTitle(before);
            if (current.isPresent()) {
                if (former.isPresent() && !former.equals(current) && !titlesInFile.contains(key(before))) {
                    bothThere(position.line(), position.title(), before, "is then removed");
                }
                return current;
            }
            if (titlesInFile.contains(key(before))) {
                mistake(position.line(), before + " is still in the file, so " + position.title() + " can't be its new name");
                return Optional.empty();
            }
            if (former.isEmpty()) {
                mistake(position.line(), "there is no position called " + before + ". If " + position.title()
                        + " is new, leave out 'formerly'");
            } else if (staying.contains(former.get().id())) {
                mistake(position.line(), "another position already says 'formerly: " + before
                        + "', and only one can be its new name");
                return Optional.empty();
            }
            return former;
        }

        private void bothThere(int line, String name, String before, String otherwise) {
            mistake(line, "the database has both " + name + " and " + before + ", so one can't become the other. "
                    + "Leave out 'formerly' to go on with " + name + "; " + before + " " + otherwise);
        }

        private Optional<CurrentOrg.Position> byTitle(String title) {
            return now.positions().stream().filter(p -> key(p.title()).equals(key(title))).findFirst();
        }

        private void compare(Position position, CurrentOrg.Position current, Optional<Position> above,
                Optional<CurrentOrg.Position> aboveNow) {
            String title = position.title();
            if (!current.title().equals(title)) {
                changes.add(new Change.PositionRenamed(current.id(), current.title(), title));
            }
            if (above.isPresent() && current.parent().isPresent()) {
                CurrentOrg.Position parent = now.positions().stream()
                        .filter(p -> p.id().equals(current.parent().get())).findFirst().orElseThrow();
                if (!aboveNow.equals(Optional.of(parent))) {
                    changes.add(new Change.PositionMoved(current.id(), title, parent.title(), above.get().title()));
                }
            }
            Optional<String> holder = current.holder().map(email -> newEmails.getOrDefault(key(email), email));
            if (!holder.equals(position.holder())) {
                changes.add(new Change.HolderChanged(current.id(), title, current.holder(), position.holder(), current.planned()));
            } else {
                current.planned().forEach(planned -> notes.add(title + " goes to " + planned
                        + ", as planned before. A file can't say that, so it stays."));
            }
            if (!current.answeredBy().equals(position.answeredBy().toString())) {
                changes.add(new Change.AnsweredByChanged(current.id(), title, current.answeredBy(), position.answeredBy()));
            }
            if (!current.charter().equals(Optional.of(position.charter().summary()))) {
                changes.add(new Change.CharterChanged(current.id(), title, current.charter().orElse(""), position.charter()));
            }
        }

        private void mistake(int line, String text) {
            mistakes.add(new Mistake(line, text));
        }

        private static String key(String text) {
            return text.toLowerCase(Locale.ROOT);
        }
    }
}
