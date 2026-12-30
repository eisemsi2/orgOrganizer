package com.orgask.setup;

import com.orgask.core.Charter;
import com.orgask.setup.OrgFile.AnsweredBy;
import com.orgask.setup.OrgFile.Model;
import com.orgask.setup.OrgFile.Person;
import com.orgask.setup.OrgFile.Position;
import com.orgask.setup.OrgFileException.Mistake;
import java.io.StringReader;
import java.net.URI;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;
import org.yaml.snakeyaml.error.MarkedYAMLException;
import org.yaml.snakeyaml.error.YAMLException;
import org.yaml.snakeyaml.nodes.MappingNode;
import org.yaml.snakeyaml.nodes.Node;
import org.yaml.snakeyaml.nodes.NodeTuple;
import org.yaml.snakeyaml.nodes.ScalarNode;
import org.yaml.snakeyaml.nodes.SequenceNode;
import org.yaml.snakeyaml.nodes.Tag;

/**
 * Reads an org file and finds everything that is wrong with it (ADR-0027 §3). It walks YAML's own tree instead of
 * mapping it to objects, because only the tree knows the line of every value and the words nobody asked for.
 */
public final class OrgFileReader {

    private static final String NOBODY = "nobody";
    private static final Pattern KEY = Pattern.compile("env:[A-Za-z_][A-Za-z0-9_]*");
    /** OrgAsk's own secrets. As a model key they would be sent to the model's address. */
    private static final Pattern OWN_SECRET = Pattern.compile("env:(ORGASK|SLACK|SPICEDB|TEMPORAL)_.*");

    private final List<Mistake> mistakes = new ArrayList<>();
    private final Map<String, Person> people = new LinkedHashMap<>();
    private final Map<String, Integer> titles = new HashMap<>();
    private final Set<Node> positions = Collections.newSetFromMap(new IdentityHashMap<>());
    private final boolean withoutEmails;
    private final boolean withoutCharters;

    private OrgFileReader(boolean withoutEmails, boolean withoutCharters) {
        this.withoutEmails = withoutEmails;
        this.withoutCharters = withoutCharters;
    }

    /** @throws OrgFileException with every mistake in it */
    public static OrgFile read(String yaml) {
        return read(yaml, new OrgFileReader(false, false));
    }

    /** The same, but people may still lack an address (ADR-0033): charters can be written and tested without them. */
    public static OrgFile readForCharters(String yaml) {
        return read(yaml, new OrgFileReader(true, false));
    }

    /** The same, and positions may still lack a charter: then their {@code answers} are empty. */
    public static OrgFile readUnfinished(String yaml) {
        return read(yaml, new OrgFileReader(true, true));
    }

    /** Only the company and the model: everything else is still to come (ADR-0033). */
    public static OrgFile.Start readStart(String yaml) {
        OrgFileReader reader = new OrgFileReader(true, true);
        Fields file = reader.fields(root(yaml), "the file", "company", "model");
        OrgFile.Start start = new OrgFile.Start(file.text("company", 0), file.has("model") ? Optional.of(reader.model(file.get("model"))) : Optional.empty());
        if (!reader.mistakes.isEmpty()) {
            throw new OrgFileException(reader.mistakes);
        }
        return start;
    }

    private static OrgFile read(String yaml, OrgFileReader reader) {
        OrgFile file = reader.file(yaml);
        if (!reader.mistakes.isEmpty()) {
            throw new OrgFileException(reader.mistakes);
        }
        return file;
    }

    private static Node root(String yaml) {
        Node root;
        try {
            root = new Yaml(new SafeConstructor(new LoaderOptions())).compose(new StringReader(yaml));
        } catch (MarkedYAMLException e) {
            int line = e.getProblemMark() == null ? 0 : e.getProblemMark().getLine() + 1;
            throw new OrgFileException(List.of(new Mistake(line, "this isn't valid YAML (" + e.getProblem()
                    + "). Text with ': ' or ' #' in it needs quotes, and lines that belong together the same indent")));
        } catch (YAMLException e) {
            throw new OrgFileException(List.of(new Mistake(0, "this isn't valid YAML: " + e.getMessage())));
        }
        if (root == null) {
            throw new OrgFileException(List.of(new Mistake(0, "the file is empty")));
        }
        return root;
    }

    private OrgFile file(String yaml) {
        Fields file = fields(root(yaml), "the file", "company", "people", "model", "org");
        String company = file.text("company", 0);
        if (file.has("people")) {
            readPeople(file.get("people"));
        }
        Optional<Model> model = file.has("model") ? Optional.of(model(file.get("model"))) : Optional.empty();
        Position top = file.has("org") ? position(file.get("org")) : null;
        if (top == null && !file.has("org")) {
            mistake(0, "the file has no 'org'");
        }
        return new OrgFile(company, List.copyOf(people.values()), model, top);
    }

    private void readPeople(Node node) {
        if (!(node instanceof MappingNode handles)) {
            mistake(line(node), "'people' must be a list of short names, each with a name and an email");
            return;
        }
        Map<String, Integer> emails = new HashMap<>();
        for (NodeTuple tuple : handles.getValue()) {
            String handle = tuple.getKeyNode() instanceof ScalarNode key ? key.getValue() : "";
            int line = line(tuple.getKeyNode());
            if (handle.isBlank() || handle.equals(NOBODY)) {
                mistake(line, "'" + handle + "' can't be a person's short name");
                continue;
            }
            Fields fields = fields(tuple.getValueNode(), handle, "name", "email", "admin", "formerly");
            String email = withoutEmails && !fields.has("email") ? "" : email(fields, "email", fields.text("email", line));
            Person person = new Person(fields.text("name", line), email,
                    fields.yes("admin"), Optional.ofNullable(email(fields, "formerly", fields.optional("formerly"))), line);
            if (people.putIfAbsent(handle, person) != null) {
                mistake(line, "'" + handle + "' is there twice");
            }
            if (email != null && !email.isEmpty() && emails.putIfAbsent(person.email(), line) != null) {
                mistake(line, email + " is used twice");
            }
        }
    }

    /** Emails are compared in lower case, as the database does. */
    private String email(Fields fields, String word, String email) {
        if (email != null && !email.matches("[^@\\s]+@[^@\\s]+")) {
            mistake(line(fields.get(word)), "'" + email + "' isn't an email address");
        }
        return email == null ? null : email.toLowerCase(Locale.ROOT);
    }

    private Model model(Node node) {
        int line = line(node);
        Fields fields = fields(node, "'model'", "url", "key", "agents", "routing");
        String url = fields.text("url", line);
        if (url != null && !isAddress(url)) {
            mistake(line(fields.get("url")), "'url' must be an address like https://api.example.com/v1, without a password");
        }
        String key = fields.text("key", line);
        if (key != null && (!KEY.matcher(key).matches() || OWN_SECRET.matcher(key).matches())) {
            // Never repeats the value: it may be the key itself.
            mistake(line(fields.get("key")), "'key' must name your key in .env, for example env:MODEL_API_KEY. Never write the "
                    + "key itself here, and don't use one of OrgAsk's own secrets");
        }
        return new Model(url, key, Optional.ofNullable(fields.optional("agents")),
                Optional.ofNullable(fields.optional("routing")));
    }

    private static boolean isAddress(String url) {
        try {
            URI uri = URI.create(url);
            return ("https".equals(uri.getScheme()) || "http".equals(uri.getScheme())) && uri.getHost() != null
                    && uri.getUserInfo() == null;
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    private Position position(Node node) {
        int line = line(node);
        if (!positions.add(node)) {   // a YAML reference (*name), which could even contain itself
            mistake(line, "the same position is there twice");
            return null;
        }
        Fields fields = fields(node, "a position", "title", "formerly", "held by", "answered by", "answers",
                "leaves to others", "knows", "reports");
        String title = fields.text("title", line);
        String name = title == null ? "a position" : title;
        if (title != null) {
            Integer other = titles.putIfAbsent(title.toLowerCase(Locale.ROOT), line);
            if (other != null) {
                mistake(line, "the title " + title + " is used twice (line " + other + ")");
            }
        }
        AnsweredBy answeredBy = answeredBy(fields);
        Optional<String> holder = holder(fields);
        if (!fields.has("held by") && answeredBy != null && answeredBy != AnsweredBy.AGENT) {
            mistake(line, "nobody answers for " + name + ": add 'held by', or 'answered by: agent'");
        }
        if (!fields.has("answers") && !withoutCharters) {
            mistake(line, name + " has no charter: say what it answers");
        }
        Charter charter = new Charter(Optional.ofNullable(fields.optional("answers")).orElse(""), Optional.ofNullable(fields.optional("leaves to others")),
                Optional.ofNullable(fields.optional("knows")));
        List<Position> reports = new ArrayList<>();
        if (fields.get("reports") instanceof SequenceNode list) {
            list.getValue().stream().map(this::position).forEach(reports::add);
        } else if (fields.has("reports")) {
            mistake(line(fields.get("reports")), "'reports' must be a list: start every position with '- title:'");
        }
        return new Position(title, Optional.ofNullable(fields.optional("formerly")), holder, answeredBy, charter,
                Collections.unmodifiableList(reports), line);
    }

    /** @return null if the file says something else, which is then a mistake */
    private AnsweredBy answeredBy(Fields fields) {
        String words = fields.optional("answered by");
        if (words == null) {
            return AnsweredBy.PERSON;
        }
        Optional<AnsweredBy> known = Arrays.stream(AnsweredBy.values()).filter(a -> a.toString().equals(words)).findFirst();
        if (known.isEmpty()) {
            mistake(line(fields.get("answered by")), "'answered by' is person, agent, or agent and person");
        }
        return known.orElse(null);
    }

    private Optional<String> holder(Fields fields) {
        String handle = fields.optional("held by");
        if (handle == null || handle.equals(NOBODY)) {
            return Optional.empty();
        }
        if (!people.containsKey(handle)) {
            mistake(line(fields.get("held by")), handle + " isn't one of the people");
        }
        return Optional.ofNullable(people.get(handle)).map(person -> "".equals(person.email()) ? person.name() : person.email());
    }

    /** The values of a mapping by their words. Unknown words, and words that are there twice, are mistakes. */
    private Fields fields(Node node, String owner, String... words) {
        Map<String, Node> values = new HashMap<>();
        if (!(node instanceof MappingNode mapping)) {
            mistake(line(node), owner + " must have fields such as '" + words[0] + ": …'");
            return new Fields(owner, values);
        }
        for (NodeTuple tuple : mapping.getValue()) {
            String word = tuple.getKeyNode() instanceof ScalarNode key ? key.getValue() : "";
            int line = line(tuple.getKeyNode());
            if (!List.of(words).contains(word)) {
                mistake(line, "unknown word '" + word + "'" + Arrays.stream(words).filter(known -> similar(word, known))
                        .findFirst().map(known -> ". Did you mean '" + known + "'?").orElse(""));
            } else if (values.containsKey(word)) {
                mistake(line, "'" + word + "' is there twice");
            } else if (!isEmpty(tuple.getValueNode())) {
                values.put(word, tuple.getValueNode());
            }
        }
        return new Fields(owner, values);
    }

    private static boolean isEmpty(Node node) {
        return node instanceof ScalarNode scalar && (Tag.NULL.equals(scalar.getTag()) || scalar.getValue().isBlank());
    }

    /** At most two letters wrong, missing, too many or swapped. */
    private static boolean similar(String word, String known) {
        int[][] distance = new int[word.length() + 1][known.length() + 1];
        for (int i = 0; i <= word.length(); i++) {
            for (int j = 0; j <= known.length(); j++) {
                distance[i][j] = i == 0 || j == 0 ? i + j : Math.min(
                        Math.min(distance[i - 1][j], distance[i][j - 1]) + 1,
                        distance[i - 1][j - 1] + (word.charAt(i - 1) == known.charAt(j - 1) ? 0 : 1));
            }
        }
        return distance[word.length()][known.length()] <= 2;
    }

    private void mistake(int line, String text) {
        mistakes.add(new Mistake(line, text));
    }

    private static int line(Node node) {
        return node.getStartMark().getLine() + 1;
    }

    private final class Fields {

        private final String owner;
        private final Map<String, Node> values;

        Fields(String owner, Map<String, Node> values) {
            this.owner = owner;
            this.values = values;
        }

        boolean has(String word) {
            return values.containsKey(word);
        }

        Node get(String word) {
            return values.get(word);
        }

        /** @param line where to report that it's missing */
        String text(String word, int line) {
            if (!has(word)) {
                mistake(line, owner + " has no '" + word + "'");
            }
            return optional(word);
        }

        /** @return null if it isn't there */
        String optional(String word) {
            if (!has(word)) {
                return null;
            }
            if (get(word) instanceof ScalarNode scalar) {
                return scalar.getValue().strip();
            }
            mistake(line(get(word)), "'" + word + "' must be one text");
            return null;
        }

        boolean yes(String word) {
            String value = optional(word);
            if (value != null && !value.matches("true|false")) {
                mistake(line(get(word)), "'" + word + "' is true or false");
            }
            return "true".equals(value);
        }
    }
}
