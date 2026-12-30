package com.orgask.setup;

import com.orgask.core.Charter;
import com.orgask.setup.OrgFile.Position;
import com.orgask.setup.OrgFileException.Mistake;
import java.io.StringReader;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.yaml.snakeyaml.DumperOptions.FlowStyle;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;
import org.yaml.snakeyaml.error.Mark;
import org.yaml.snakeyaml.error.YAMLException;
import org.yaml.snakeyaml.nodes.MappingNode;
import org.yaml.snakeyaml.nodes.Node;
import org.yaml.snakeyaml.nodes.NodeTuple;
import org.yaml.snakeyaml.nodes.ScalarNode;
import org.yaml.snakeyaml.nodes.SequenceNode;
import org.yaml.snakeyaml.nodes.Tag;

/**
 * Changes charters in the text of an org file. Only the changed values are replaced, so comments, order and layout stay
 * (ADR-0029 §7). SnakeYAML can write YAML, but not without rewriting all of it.
 */
public final class OrgFileEditor {

    private final String yaml;
    private final String lineBreak;
    private final List<Replacement> replacements = new ArrayList<>();
    private final Set<String> found = new HashSet<>();

    private record Replacement(int from, int to, String text) {}

    private OrgFileEditor(String yaml) {
        this.yaml = yaml;
        this.lineBreak = yaml.contains("\r\n") ? "\r\n" : "\n";
    }

    /**
     * @param charters the new charters by title
     * @return the file with these charters and no other difference
     * @throws OrgFileException if the file has mistakes, or a charter can't be changed without touching something else
     */
    public static String withCharters(String yaml, Map<String, Charter> charters) {
        OrgFile before = OrgFileReader.readUnfinished(yaml);
        OrgFileEditor editor = new OrgFileEditor(yaml);
        editor.position(value(compose(yaml), "org"), before.top(), charters);
        charters.keySet().stream().filter(title -> !editor.found.contains(title)).findFirst().ifPresent(title -> {
            throw refused(0, title, "the file has no such position");
        });
        String changed = editor.apply();
        if (!saysTheSame(changed, before, charters)) {
            throw refused(0, String.join(", ", charters.keySet()), "that would change something else in the file");
        }
        return changed;
    }

    /**
     * @param emails for everybody who has none, in the order of the file; blank if it's still missing
     * @return the file with these addresses and no other difference
     * @throws OrgFileException if it isn't an address, or somebody else has it
     */
    public static String withEmails(String yaml, List<String> emails) {
        OrgFile before = OrgFileReader.readUnfinished(yaml);
        if (emails.size() != before.people().stream().filter(person -> person.email().isEmpty()).count()) {
            throw new IllegalArgumentException("%d addresses for %d people without one".formatted(emails.size(),
                    before.people().stream().filter(person -> person.email().isEmpty()).count()));
        }
        OrgFileEditor editor = new OrgFileEditor(yaml);
        List<OrgFile.Person> people = new ArrayList<>();
        List<NodeTuple> nodes = value(compose(yaml), "people") instanceof MappingNode map ? map.getValue() : List.of();
        int next = 0;
        for (int i = 0; i < nodes.size(); i++) {
            OrgFile.Person person = before.people().get(i);
            String email = person.email().isEmpty() ? emails.get(next++).strip() : "";
            if (!email.isEmpty()) {
                editor.email((MappingNode) nodes.get(i).getValueNode(), email);
            }
            people.add(new OrgFile.Person(person.name(), email.isEmpty() ? person.email() : email.toLowerCase(Locale.ROOT), person.admin(),
                    person.formerly(), 0));
        }
        String changed = editor.apply();
        if (!people(OrgFileReader.readUnfinished(changed)).equals(people)) {
            throw new OrgFileException(List.of(new Mistake(0, "the addresses can't be added: that would change something else in the file")));
        }
        return changed;
    }

    private void email(MappingNode node, String email) {
        Optional<NodeTuple> field = field(node, "email");
        if (field.isEmpty()) {
            add(node, "email", email, field(node, "name").orElseThrow());
        } else {
            int at = offset(field.get().getKeyNode().getEndMark()) + 1;   // behind the colon
            replacements.add(new Replacement(at, at, " " + (isOneLine(node) ? inOneLine(email) : written(email, 0, false))));
        }
    }

    private void position(Node node, Position position, Map<String, Charter> charters) {
        Charter to = charters.get(position.title());
        if (to != null) {
            found.add(position.title());
            charter((MappingNode) node, position, to);
        }
        if (value(node, "reports") instanceof SequenceNode reports) {
            for (int i = 0; i < reports.getValue().size(); i++) {
                position(reports.getValue().get(i), position.reports().get(i), charters);
            }
        }
    }

    private void charter(MappingNode node, Position position, Charter to) {
        Charter from = position.charter();
        // A new part goes below the one before it, and the first one below the title and who answers.
        NodeTuple above = Stream.of("title", "formerly", "held by", "answered by").flatMap(word -> field(node, word).stream())
                .max(Comparator.comparingInt(this::end)).orElseThrow();
        above = part(node, position, "answers", Optional.of(from.answers()).filter(text -> !text.isEmpty()),
                Optional.of(to.answers()).filter(text -> !text.isEmpty()), above);
        above = part(node, position, "leaves to others", from.leavesToOthers(), to.leavesToOthers(), above);
        part(node, position, "knows", from.knows(), to.knows(), above);
    }

    private NodeTuple part(MappingNode node, Position position, String word, Optional<String> from, Optional<String> to,
            NodeTuple above) {
        Optional<NodeTuple> field = field(node, word);
        if (!from.equals(to)) {
            if (to.isEmpty()) {
                remove(position, field.orElseThrow());
            } else if (field.isPresent()) {
                replace(node, field.get(), to.get());
            } else {
                add(node, word, to.get(), above);
            }
        }
        return field.orElse(above);
    }

    private void replace(MappingNode node, NodeTuple field, String text) {
        int from = offset(field.getValueNode().getStartMark());
        int to = end(field);
        String space = from == to ? " " : "";   // "answers:" with nothing behind it
        int indent = field.getKeyNode().getStartMark().getColumn();
        String written = written(text, indent, isOneLine(node));
        if (written.startsWith("|")) {   // over several lines
            if (goesOnFurtherIn(endOfLine(to), indent)) {
                written = quoted(text);
            } else {   // a comment behind the old text would become part of the new one, except behind the "|"
                int end = endOfLine(to);
                written = "|" + yaml.substring(to, end) + written.substring(1);
                to = end;
            }
        }
        replacements.add(new Replacement(from, to, space + written));
    }

    /** Whether the next line that isn't empty is indented further: below a text over several lines, it would be part of it. */
    private boolean goesOnFurtherIn(int endOfLine, int indent) {
        return yaml.substring(endOfLine).lines().filter(line -> !line.isBlank()).findFirst()
                .filter(line -> line.length() > indent && line.substring(0, indent + 1).isBlank()).isPresent();
    }

    private void add(MappingNode node, String word, String text, NodeTuple above) {
        if (isOneLine(node)) {
            replacements.add(new Replacement(end(above), end(above), ", " + word + ": " + (word.equals("email") ? inOneLine(text) : quoted(text))));
            return;
        }
        int at = endOfLine(end(above));
        int indent = above.getKeyNode().getStartMark().getColumn();
        replacements.add(new Replacement(at, at, lineBreak + " ".repeat(indent) + word + ": " + written(text, indent, false)));
    }

    private void remove(Position position, NodeTuple field) {
        int key = offset(field.getKeyNode().getStartMark());
        int line = key - field.getKeyNode().getStartMark().getColumn();
        if (!yaml.substring(line, key).isBlank()) {
            throw refused(field.getKeyNode().getStartMark().getLine() + 1, position.title(),
                    "'" + ((ScalarNode) field.getKeyNode()).getValue() + "' shares its line with something else");
        }
        int to = yaml.indexOf('\n', end(field));
        replacements.add(new Replacement(line, to < 0 ? yaml.length() : to + 1, ""));
    }

    /** From the last to the first, so that the places of the others stay right. Several at one place keep their order. */
    private String apply() {
        StringBuilder text = new StringBuilder(yaml);
        replacements.reversed().stream().sorted(Comparator.comparingInt(replacement -> -replacement.from()))
                .forEach(replacement -> text.replace(replacement.from(), replacement.to(), replacement.text()));
        return text.toString();
    }

    // ------------------------------------------------------------------ places in the text

    /** Marks count characters as people do, Java strings don't: an emoji is one there and two here. */
    private int offset(Mark mark) {
        return yaml.offsetByCodePoints(0, mark.getIndex());
    }

    /** Behind the value. A text over several lines ends behind its last line, not behind the empty lines that follow. */
    private int end(NodeTuple field) {
        int from = offset(field.getValueNode().getStartMark());
        int to = offset(field.getValueNode().getEndMark());
        while (to > from && Character.isWhitespace(yaml.charAt(to - 1))) {
            to--;
        }
        return to;
    }

    private int endOfLine(int at) {
        int end = yaml.indexOf('\n', at);   // a file can have both kinds of line breaks
        return end < 0 ? yaml.length() : end > at && yaml.charAt(end - 1) == '\r' ? end - 1 : end;
    }

    private static boolean isOneLine(MappingNode node) {
        return node.getFlowStyle() == FlowStyle.FLOW;
    }

    // ------------------------------------------------------------------ how a text is written

    private String written(String text, int indent, boolean oneLine) {
        if (!oneLine && text.contains("\n")) {
            String inside = " ".repeat(indent + 2);
            return "|" + text.lines().map(line -> lineBreak + (line.isBlank() ? "" : inside + line)).collect(Collectors.joining());
        }
        return !oneLine && isPlain(text) ? text : quoted(text);
    }

    /** For a value between { and }. */
    static String inOneLine(String text) {
        return isPlain(text) && text.chars().noneMatch(c -> ",{}[]".indexOf(c) >= 0) ? text : quoted(text);
    }

    /** Whether YAML reads it as this very text without quotes. */
    static boolean isPlain(String text) {
        try {
            return compose("k: " + text) instanceof MappingNode map && map.getValue().size() == 1
                    && map.getValue().getFirst().getValueNode() instanceof ScalarNode scalar && scalar.isPlain()
                    && scalar.getValue().equals(text) && Tag.STR.equals(scalar.getTag());
        } catch (YAMLException e) {
            return false;
        }
    }

    static String quoted(String text) {
        return '"' + text.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n").replace("\t", "\\t") + '"';
    }

    // ------------------------------------------------------------------ the file

    private static Node compose(String yaml) {
        return new Yaml(new SafeConstructor(new LoaderOptions())).compose(new StringReader(yaml));
    }

    private static Node value(Node node, String word) {
        return field((MappingNode) node, word).map(NodeTuple::getValueNode).orElse(null);
    }

    private static Optional<NodeTuple> field(MappingNode node, String word) {
        return node.getValue().stream().filter(tuple -> tuple.getKeyNode() instanceof ScalarNode key && key.getValue().equals(word))
                .findFirst();
    }

    /** The last word on every change: whatever went wrong above, a file that says anything else isn't returned. */
    private static boolean saysTheSame(String changed, OrgFile before, Map<String, Charter> charters) {
        try {
            OrgFile after = OrgFileReader.readUnfinished(changed);
            return new OrgFile(after.company(), people(after), after.model(), withoutLines(after.top(), Map.of()))
                    .equals(new OrgFile(before.company(), people(before), before.model(), withoutLines(before.top(), charters)));
        } catch (OrgFileException e) {
            return false;
        }
    }

    private static List<OrgFile.Person> people(OrgFile file) {
        return file.people().stream().map(person -> new OrgFile.Person(person.name(), person.email(), person.admin(),
                person.formerly(), 0)).toList();
    }

    private static Position withoutLines(Position position, Map<String, Charter> charters) {
        return new Position(position.title(), position.formerly(), position.holder(), position.answeredBy(),
                charters.getOrDefault(position.title(), position.charter()),
                position.reports().stream().map(report -> withoutLines(report, charters)).toList(), 0);
    }

    private static OrgFileException refused(int line, String title, String why) {
        return new OrgFileException(List.of(new Mistake(line, "the charter of " + title + " can't be changed: " + why)));
    }
}
