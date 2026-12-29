package com.orgask.setup;

import com.orgask.core.Charter;
import com.orgask.setup.OrgFile.AnsweredBy;
import com.orgask.setup.OrgFile.Model;
import com.orgask.setup.OrgFile.Person;
import com.orgask.setup.OrgFile.Position;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/** One difference between a file and the database. {@link #toString()} is what the preview shows. */
sealed interface Change {

    record NewCompany(String name) implements Change {
        @Override
        public String toString() {
            return "+ the company " + name;
        }
    }

    record CompanyRenamed(String from, String to) implements Change {
        @Override
        public String toString() {
            return "~ the company " + from + " is now called " + to;
        }
    }

    record NewPerson(Person person) implements Change {
        @Override
        public String toString() {
            return "+ " + person.name() + " (" + person.email() + ") joins" + (person.admin() ? " as an admin" : "");
        }
    }

    record PersonChanged(CurrentOrg.Person from, Person to) implements Change {
        @Override
        public String toString() {
            String what = Stream.of(
                    from.active() ? "" : "is back",
                    from.name().equals(to.name()) ? "" : "is now called " + to.name(),
                    from.email().equals(to.email()) ? "" : "now has the email " + to.email(),
                    from.admin() == to.admin() ? "" : to.admin() ? "becomes an admin" : "is no longer an admin")
                    .filter(s -> !s.isEmpty()).collect(Collectors.joining(", "));
            return "~ " + from.name() + " (" + from.email() + ") " + what;
        }
    }

    record PersonLeaves(CurrentOrg.Person person) implements Change {
        @Override
        public String toString() {
            return "- " + person.name() + " (" + person.email() + ") leaves, and can no longer ask or answer";
        }
    }

    record NewModel(Model model) implements Change {
        @Override
        public String toString() {
            return "+ the model at " + model.url() + ", with the key " + model.key() + models(model);
        }
    }

    record ModelChanged(CurrentOrg.Model from, Model to) implements Change {
        @Override
        public String toString() {
            Model before = from.model();
            return "~ the model is now at " + to.url() + ", with the key " + to.key() + models(to)
                    + "\n    before: " + before.url() + ", with the key " + before.key() + models(before)
                    + (from.apiStyle().equals(CurrentOrg.Model.API_STYLE) ? "" : ", with the API style " + from.apiStyle());
        }
    }

    private static String models(Model model) {
        return model.agents().map(m -> ", agents: " + m).orElse("")
                + model.routing().map(m -> ", routing: " + m).orElse(", routing by rules");
    }

    /** @param under the title of the position above; empty for the top one */
    record NewPosition(Position position, Optional<String> under) implements Change {
        @Override
        public String toString() {
            return "+ " + position.title() + under.map(" under "::concat).orElse(" at the top")
                    + ", answered by " + position.answeredBy() + ", " + held(position.holder())
                    + lines("+", position.charter().summary().lines().toList());
        }
    }

    record PositionRenamed(UUID id, String from, String to) implements Change {
        @Override
        public String toString() {
            return "~ " + from + " is now called " + to;
        }
    }

    record PositionMoved(UUID id, String title, String from, String to) implements Change {
        @Override
        public String toString() {
            return "~ " + title + " moves from " + from + " to " + to;
        }
    }

    /** @param planned hand-overs that are cancelled, because the file says something else */
    record HolderChanged(UUID id, String title, Optional<String> from, Optional<String> to, List<String> planned)
            implements Change {
        @Override
        public String toString() {
            return "~ " + title + " is now " + held(to) + " (before: " + from.orElse("nobody") + ")" + cancelled(planned);
        }
    }

    record AnsweredByChanged(UUID id, String title, String from, AnsweredBy to) implements Change {
        @Override
        public String toString() {
            return "~ " + title + " is now answered by " + to + " (before: " + from + ")";
        }
    }

    record CharterChanged(UUID id, String title, String from, Charter to) implements Change {
        @Override
        public String toString() {
            List<String> before = from.lines().toList();
            List<String> after = to.summary().lines().toList();
            return "~ " + title + " has a new charter"
                    + lines("-", before.stream().filter(line -> !after.contains(line)).toList())
                    + lines("+", after.stream().filter(line -> !before.contains(line)).toList());
        }
    }

    /** @param delegates whose access ends with the position */
    record PositionRemoved(UUID id, String title, List<String> delegates, List<String> planned) implements Change {
        @Override
        public String toString() {
            return "- " + title + " is removed; its history stays"
                    + (delegates.isEmpty() ? "" : "\n    no longer delegates: " + String.join(", ", delegates))
                    + cancelled(planned);
        }
    }

    private static String cancelled(List<String> planned) {
        return planned.stream().map(p -> "\n    the hand-over to " + p + " is cancelled").collect(Collectors.joining());
    }

    private static String held(Optional<String> holder) {
        return holder.map("held by "::concat).orElse("held by nobody");
    }

    private static String lines(String sign, List<String> lines) {
        return lines.stream().map(line -> "\n    " + sign + " " + line).collect(Collectors.joining());
    }
}
