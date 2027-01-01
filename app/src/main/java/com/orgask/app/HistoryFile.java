package com.orgask.app;

import com.orgask.core.Charter;
import com.orgask.orchestration.charters.ReviewStopped;
import com.orgask.setup.CharterChange;
import com.orgask.setup.CharterChange.How;
import com.orgask.setup.CharterChange.Share;
import com.orgask.setup.CharterChange.Tests;
import com.orgask.setup.CharterHistory;
import com.orgask.setup.OrgFileException;
import java.io.IOException;
import java.io.InputStream;
import java.time.DateTimeException;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * The history of an org file as text: a line of JSON for each change (ADR-0034). Lines of changes that stay the same aren't written
 * anew, so nothing gets lost that a later version of OrgAsk has put there.
 */
final class HistoryFile {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final List<String> lines;
    private final CharterHistory history;

    /** @throws ReviewStopped if it can't be read; the message says where */
    HistoryFile(String text) {
        this.lines = text.lines().toList();
        List<CharterChange> changes = new ArrayList<>();
        for (int i = 0; i < lines.size(); i++) {
            try {
                changes.add(change(JSON.readTree(lines.get(i))));
            } catch (JacksonException | IllegalArgumentException | DateTimeException e) {
                throw unreadable("line " + (i + 1) + ": this isn't a change that OrgAsk has written");
            }
        }
        try {
            this.history = new CharterHistory(changes);
        } catch (OrgFileException e) {
            throw unreadable(e.getMessage());
        }
    }

    /**
     * Reads it where it comes before something else.
     *
     * @throws IllegalArgumentException if that isn't a number of bytes
     * @throws ReviewStopped            if it can't be read
     */
    static HistoryFile read(String bytes, InputStream input) throws IOException {
        return new HistoryFile(ChartersCommand.text(input.readNBytes(Integer.parseInt(bytes)),
                "The history isn't in UTF-8, so changing it could damage it. Save it as UTF-8 first."));
    }

    private HistoryFile(List<String> lines, CharterHistory history) {
        this.lines = lines;
        this.history = history;
    }

    private static ReviewStopped unreadable(String why) {
        return new ReviewStopped("The history can't be read.\n  " + why + "\nRepair the line, or take the file away to start a new history.");
    }

    CharterHistory history() {
        return history;
    }

    HistoryFile with(CharterHistory now) {
        List<String> all = new ArrayList<>();
        for (int i = 0; i < now.changes().size(); i++) {
            CharterChange change = now.changes().get(i);
            boolean same = i < lines.size() && history.changes().get(i).equals(change);
            all.add(same ? lines.get(i) : JSON.writeValueAsString(json(change)));
        }
        return new HistoryFile(List.copyOf(all), now);
    }

    String lines() {
        return lines.stream().map(line -> line + "\n").collect(Collectors.joining());
    }

    // ------------------------------------------------------------------ writing

    private static ObjectNode json(CharterChange change) {
        ObjectNode json = JSON.createObjectNode().put("change", change.number()).put("at", change.at().toString()).put("who", change.who())
                .put("how", change.how().name().toLowerCase(Locale.ROOT));
        ArrayNode why = json.putArray("why");
        change.why().forEach(why::add);
        ObjectNode charters = json.putObject("charters");
        change.charters().forEach((title, charter) -> charter.ifPresentOrElse(some -> {
            ObjectNode parts = charters.putObject(title).put("answers", some.answers());
            some.leavesToOthers().ifPresent(text -> parts.put("leaves to others", text));
            some.knows().ifPresent(text -> parts.put("knows", text));
        }, () -> charters.putNull(title)));
        if (!change.tests().isEmpty()) {
            ArrayNode all = json.putArray("tests");
            for (Tests tests : change.tests()) {
                ObjectNode one = all.addObject().put("about", tests.about()).put("model", tests.model()).put("questions", tests.questions());
                share(one.putObject("right"), tests.right());
                share(one.putObject("only"), tests.only());
                tests.answered().ifPresent(answered -> share(one.putObject("answered"), answered));
                tests.verdict().ifPresent(verdict -> one.put("verdict", verdict));
            }
        }
        return json;
    }

    private static void share(ObjectNode json, Share share) {
        share.before().ifPresent(before -> json.put("before", before));
        json.put("after", share.after());
    }

    // ------------------------------------------------------------------ reading; anything unexpected is an IllegalArgumentException

    private static CharterChange change(JsonNode json) {
        Map<String, Optional<Charter>> charters = new LinkedHashMap<>();
        for (Map.Entry<String, JsonNode> entry : required(json, "charters", JsonNode::isObject).properties()) {
            JsonNode parts = entry.getValue();
            charters.put(entry.getKey(), parts.isNull() ? Optional.empty()
                    : Optional.of(new Charter(text(parts, "answers"), optional(parts, "leaves to others"), optional(parts, "knows"))));
        }
        List<Tests> tests = new ArrayList<>();
        for (JsonNode one : json.has("tests") ? required(json, "tests", JsonNode::isArray) : JSON.createArrayNode()) {
            tests.add(new Tests(text(one, "about"), text(one, "model"), required(one, "questions", JsonNode::isInt).intValue(), share(one, "right"), share(one, "only"),
                    one.has("answered") ? Optional.of(share(one, "answered")) : Optional.empty(), optional(one, "verdict")));
        }
        List<String> why = new ArrayList<>();
        required(json, "why", JsonNode::isArray).forEach(reason -> why.add(string(reason)));
        return new CharterChange(required(json, "change", JsonNode::isInt).intValue(), OffsetDateTime.parse(text(json, "at")), text(json, "who"),
                How.valueOf(text(json, "how").toUpperCase(Locale.ROOT)), why, charters, tests);
    }

    private static Share share(JsonNode json, String field) {
        JsonNode share = required(json, field, JsonNode::isObject);
        return new Share(share.has("before") ? OptionalDouble.of(required(share, "before", JsonNode::isNumber).doubleValue()) : OptionalDouble.empty(),
                required(share, "after", JsonNode::isNumber).doubleValue());
    }

    private static String text(JsonNode json, String field) {
        return string(required(json, field, JsonNode::isString));
    }

    private static Optional<String> optional(JsonNode json, String field) {
        return json.has(field) ? Optional.of(text(json, field)) : Optional.empty();
    }

    private static String string(JsonNode json) {
        if (!json.isString()) {
            throw new IllegalArgumentException("not a text");
        }
        return json.stringValue();
    }

    private static JsonNode required(JsonNode json, String field, Predicate<JsonNode> kind) {
        JsonNode found = json.get(field);
        if (found == null || !kind.test(found)) {
            throw new IllegalArgumentException("no " + field);
        }
        return found;
    }
}
