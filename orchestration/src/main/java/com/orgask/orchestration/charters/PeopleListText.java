package com.orgask.orchestration.charters;

import com.orgask.graph.BindingKind;
import com.orgask.orchestration.charters.PeopleList.Member;
import com.orgask.orchestration.charters.PeopleList.Person;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;

/** The org that was read from a list, for the person who wrote the list. */
public final class PeopleListText {

    private record Line(String title, String who, boolean guessed) {}

    private PeopleListText() {}

    /** What the person should know before pasting anything. */
    public static String before(String model, String provider) {
        return "Everything you paste goes to your model provider, %s, except email addresses. Leave out what it shouldn't get, such as phone numbers or birthdays.%s"
                .formatted(provider, ReviewText.isPriced(model) ? " It costs less than 1 cent." : "");
    }

    public static String of(PeopleList.Read read, String model) {
        List<Line> lines = new ArrayList<>();
        lines(read.top(), "", lines);
        int titles = lines.stream().mapToInt(line -> line.title().length()).max().orElse(0) + 4;
        int who = lines.stream().mapToInt(line -> line.who().length()).max().orElse(0) + 4;
        long guesses = lines.stream().filter(Line::guessed).count();
        List<String> parts = new ArrayList<>();
        parts.add(ReviewText.count(lines.size(), "position") + ", " + (read.people().size() == 1 ? "1 person" : read.people().size() + " people"));
        parts.add(lines.stream().map(line -> pad(line.title(), titles) + (line.guessed() ? pad(line.who(), who) + "?" : line.who()))
                .collect(Collectors.joining("\n")));
        if (guesses > 0) {
            parts.add("?  Your list doesn't say who %s to, so it's a guess.".formatted(guesses == 1 ? "this position reports" : "these positions report"));
        }
        if (!read.notInList().isEmpty()) {
            parts.add("These words aren't in your list: " + String.join(", ", read.notInList()) + ".");
        }
        if (!read.notUsed().isEmpty()) {
            parts.add("Not used from your list:\n" + read.notUsed().stream().map(part -> "     \"" + part + "\"").collect(Collectors.joining("\n")));
        }
        parts.add("Used " + ReviewText.usage(read.used().calls(), read.used().tokens(), model) + ".");
        return String.join("\n\n", parts);
    }

    private static void lines(Member member, String indent, List<Line> lines) {
        String holder = member.holder().map(Person::name).orElse("nobody yet");
        lines.add(new Line(indent + member.title(), member.answeredBy() == BindingKind.AGENT ? "an agent"
                : member.answeredBy() == BindingKind.HYBRID ? "an agent, checked by " + holder : holder, member.guessed()));
        member.reports().forEach(report -> lines(report, indent + "  ", lines));
    }

    private static String pad(String text, int width) {
        return text + " ".repeat(width - text.length());
    }
}
