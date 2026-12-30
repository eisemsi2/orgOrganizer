package com.orgask.setup;

import com.orgask.setup.OrgFile.AnsweredBy;
import com.orgask.setup.OrgFile.Person;
import com.orgask.setup.OrgFile.Position;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Writes a new org file, the way a person would (ADR-0033). It has no charters yet, and an address that is missing stays open.
 * Files that exist are only changed by {@link OrgFileEditor}, because this would lose comments and layout.
 */
public final class OrgFileWriter {

    private OrgFileWriter() {}

    public static String write(OrgFile file) {
        StringBuilder yaml = new StringBuilder("company: " + text(file.company()) + "\n\npeople:\n");
        Map<Person, String> names = shortNames(file.people());
        names.forEach((person, name) -> yaml.append("  %s: { name: %s, email: %s}\n".formatted(name, OrgFileEditor.inOneLine(person.name()),
                person.email().isEmpty() ? "" : OrgFileEditor.inOneLine(person.email()) + " ")));
        file.model().ifPresent(model -> {
            yaml.append("\nmodel:\n  url: ").append(text(model.url())).append("\n  key: ").append(text(model.key())).append('\n');
            model.agents().ifPresent(agents -> yaml.append("  agents: ").append(text(agents)).append('\n'));
            model.routing().ifPresent(routing -> yaml.append("  routing: ").append(text(routing)).append('\n'));
        });
        position(file.top(), "org:\n  ", "  ", names, yaml.append('\n'));
        return yaml.toString();
    }

    /** @param first what stands before the title */
    private static void position(Position position, String first, String indent, Map<Person, String> names, StringBuilder yaml) {
        yaml.append(first).append("title: ").append(text(position.title())).append('\n');
        Optional<String> holder = position.holder().map(wanted -> names.entrySet().stream().filter(entry -> wanted.equals(entry.getKey().email().isEmpty()
                ? entry.getKey().name() : entry.getKey().email())).findFirst().orElseThrow().getValue());
        if (holder.isPresent() || position.answeredBy() != AnsweredBy.AGENT) {
            yaml.append(indent).append("held by: ").append(holder.orElse("nobody")).append('\n');
        }
        if (position.answeredBy() != AnsweredBy.PERSON) {
            yaml.append(indent).append("answered by: ").append(position.answeredBy()).append('\n');
        }
        if (!position.reports().isEmpty()) {
            yaml.append(indent).append("reports:\n");
            position.reports().forEach(report -> position(report, indent + "  - ", indent + "    ", names, yaml));
        }
    }

    /** "Mia Kern" is mia-kern. */
    private static Map<Person, String> shortNames(List<Person> people) {
        Map<Person, String> names = new LinkedHashMap<>();
        Set<String> taken = new HashSet<>(Set.of("nobody"));
        for (Person person : people) {
            String letters = person.name().toLowerCase(Locale.ROOT).replaceAll("[^\\p{L}\\p{N}]+", "-").replaceAll("^-|-$", "");
            String name = letters.isEmpty() ? "person" : letters;
            String unique = name;
            for (int i = 2; !taken.add(unique); i++) {
                unique = name + "-" + i;
            }
            names.put(person, text(unique));
        }
        return names;
    }

    private static String text(String text) {
        return OrgFileEditor.isPlain(text) ? text : OrgFileEditor.quoted(text);
    }
}
