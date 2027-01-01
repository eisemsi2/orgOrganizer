package com.orgask.setup;

import com.orgask.core.Charter;
import com.orgask.setup.CharterChange.How;
import com.orgask.setup.CharterChange.Share;
import com.orgask.setup.CharterChange.Tests;
import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

/** {@link CharterHistory} as text for a terminal. */
public final class CharterHistoryText {

    private static final DateTimeFormatter WHEN = DateTimeFormatter.ofPattern("d MMM uuuu, HH:mm", Locale.ENGLISH);
    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("d MMM uuuu", Locale.ENGLISH);
    private static final int LONGEST_REASON = 90;

    private CharterHistoryText() {}

    /** All changes, the newest first. */
    public static String of(CharterHistory history) {
        if (history.changes().isEmpty()) {
            return "There are no changes yet.";
        }
        List<List<String>> rows = new ArrayList<>();
        rows.add(List.of("", "when", "who", "changed", "right position", "nobody else", "", ""));
        for (CharterChange change : history.changes().reversed()) {
            List<Tests> compared = change.tests().stream().filter(tests -> tests.verdict().isPresent()).toList();
            Optional<Tests> shown = compared.size() == 1 ? Optional.of(compared.getFirst())
                    : change.tests().stream().filter(tests -> tests.about().equals(Tests.REVIEW)).findFirst();
            boolean oneByOne = compared.size() > 1;
            rows.add(List.of(String.valueOf(change.number()), WHEN.format(change.at()), who(change), count(change.charters().size(), "charter"),
                    oneByOne ? "one by one" : shown.map(Tests::right).map(CharterHistoryText::inOneCell).orElse(""),
                    oneByOne ? "" : shown.map(Tests::only).map(CharterHistoryText::inOneCell).orElse(""),
                    oneByOne ? "" : shown.flatMap(Tests::verdict).orElse(""), why(change)));
        }
        return table(rows) + "\n\nEvery change was tested with its own questions, so compare the numbers in one line, not from line to line.";
    }

    /** One change that the history has, with the charters before and after. */
    public static String of(CharterHistory history, int number) {
        CharterChange change = history.changes().get(number - 1);
        List<String> parts = new ArrayList<>();
        parts.add("Change %d, %s, %s, %s".formatted(number, WHEN.format(change.at()), who(change), switch (change.how()) {
            case How.ASSISTANT -> "with the assistant";
            case How.HAND -> "by hand";
            case How.RESTORE -> "restored";
        }));
        parts.add(change.why().isEmpty() ? "Why this was changed was erased." : String.join("\n", change.why()));
        parts.add(difference(history.after(number - 1), change.charters()));
        parts.add(change.tests().isEmpty() ? "Not tested." : change.tests().stream()
                .map(CharterHistoryText::tested).collect(Collectors.joining("\n\n")));
        return parts.stream().filter(part -> !part.isEmpty()).collect(Collectors.joining("\n\n"));
    }

    /** Old and new wording of the charters that change; those that are empty now are gone. */
    public static String difference(Map<String, Charter> before, Map<String, Optional<Charter>> after) {
        List<String> lines = new ArrayList<>();
        after.forEach((title, charter) -> {
            if (charter.equals(Optional.of(CharterChange.ERASED))) {
                lines.add("     " + title + ": what it said after this change was erased");
                return;
            }
            if (CharterChange.ERASED.equals(before.get(title))) {
                lines.add("     " + title + ": what it said before this change was erased");
            }
            Map<String, String> old = parts(Optional.ofNullable(before.get(title)));
            if (charter.isEmpty()) {
                lines.add("     " + title + " has no charter any more." + (old.isEmpty() ? "" : " It had:"));
                old.forEach((part, text) -> lines.add("       - " + (part.equals("answers") ? "" : part + ": ") + text));
                return;
            }
            Map<String, String> now = parts(charter);
            for (String part : List.of("answers", "leaves to others", "knows")) {
                if (!Optional.ofNullable(old.get(part)).equals(Optional.ofNullable(now.get(part)))) {
                    lines.add("     " + title + ", " + part);
                    Optional.ofNullable(old.get(part)).ifPresent(text -> lines.add("       - " + text));
                    Optional.ofNullable(now.get(part)).ifPresent(text -> lines.add("       + " + text));
                }
            }
        });
        return String.join("\n", lines);
    }

    /** Where a history says these words. */
    static List<String> saying(CharterHistory history, Words words) {
        List<String> places = new ArrayList<>();
        for (CharterChange change : history.changes()) {
            CharterChange without = change.without(words);
            without.charters().forEach((title, charter) -> {
                if (!charter.equals(change.charters().get(title))) {
                    places.add("%s, change %d of %s".formatted(oneLine(title), change.number(), day(change.at())));
                }
            });
            places.addAll(whoAndWhy(change.number(), change.at(), !without.who().equals(change.who()),
                    !without.why().equals(change.why()) || !without.tests().equals(change.tests())));
        }
        return places;
    }

    static List<String> whoAndWhy(int number, OffsetDateTime at, boolean who, boolean why) {
        List<String> places = new ArrayList<>();
        if (who) {
            places.add("who made change %d of %s".formatted(number, day(at)));
        }
        if (why) {
            places.add("why change %d of %s was made".formatted(number, day(at)));
        }
        return places;
    }

    static String day(OffsetDateTime at) {
        return DAY.format(at);
    }

    private static Map<String, String> parts(Optional<Charter> charter) {
        Map<String, String> parts = new LinkedHashMap<>();
        charter.ifPresent(some -> {
            if (!some.answers().isEmpty()) {
                parts.put("answers", oneLine(some.answers()));
            }
            some.leavesToOthers().ifPresent(text -> parts.put("leaves to others", oneLine(text)));
            some.knows().ifPresent(text -> parts.put("knows", oneLine(text)));
        });
        return parts;
    }

    private static String tested(Tests tests) {
        String questions = count(tests.questions(), "question");
        List<String> lines = new ArrayList<>();
        lines.add(tests.right().before().isPresent()
                ? "%s: tested with %s, with the old and the new charters:".formatted(capital(oneLine(tests.about())), questions)
                : "Tested with %s of a review, %s:".formatted(questions, tests.about().equals(Tests.REVIEW) ? "after the change" : "before the last step of this run"));
        lines.add(inOneLine(tests.right()) + "   reached the right position");
        lines.add(inOneLine(tests.only()) + "   reached nobody else");
        tests.answered().ifPresent(answered -> lines.add(inOneLine(answered) + "   of those for agents have their answer in the charter"));
        lines.add("     " + tests.verdict().map(verdict -> capital(verdict) + ". ").orElse("") + "Asked with " + tests.model() + ".");
        return String.join("\n", lines);
    }

    private static String inOneCell(Share share) {
        return (share.before().isPresent() ? percent(share.before().getAsDouble()) + " → " : "") + percent(share.after());
    }

    private static String inOneLine(Share share) {
        return "     %4s".formatted(share.before().isPresent() ? percent(share.before().getAsDouble()) : percent(share.after()))
                + (share.before().isPresent() ? " → %-4s".formatted(percent(share.after())) : "");
    }

    private static String percent(double share) {
        return Math.round(share * 100) + "%";
    }

    private static String table(List<List<String>> rows) {
        int columns = rows.getFirst().size();
        List<Integer> widths = IntStream.range(0, columns).mapToObj(column -> rows.stream().map(row -> row.get(column)).mapToInt(String::length).max().orElse(0)).toList();
        Function<List<String>, String> line = row -> IntStream.range(0, columns).mapToObj(column -> column == 0
                ? " ".repeat(widths.get(0) - row.get(0).length()) + row.get(0) : row.get(column) + " ".repeat(widths.get(column) - row.get(column).length()))
                .collect(Collectors.joining("   ")).stripTrailing();
        return rows.stream().map(line).collect(Collectors.joining("\n"));
    }

    static String why(CharterChange change) {
        return change.why().isEmpty() ? "reason erased" : shortened(String.join("; ", change.why()));
    }

    /** Whoever asks to be erased has an empty name in the file. */
    static String who(CharterChange change) {
        return change.who().isBlank() ? "unknown" : oneLine(change.who());
    }

    static String shortened(String text) {
        String line = oneLine(text);
        return line.length() <= LONGEST_REASON ? line : line.substring(0, LONGEST_REASON - 2).strip() + " …";
    }

    static String oneLine(String text) {
        return text.strip().replaceAll("\\s*\\R\\s*", " / ").replaceAll("\\p{Cntrl}", " ");
    }

    private static String capital(String text) {
        return text.isEmpty() ? text : text.substring(0, 1).toUpperCase(Locale.ROOT) + text.substring(1);
    }

    private static String count(int number, String what) {
        return number + " " + what + (number == 1 ? "" : "s");
    }
}
