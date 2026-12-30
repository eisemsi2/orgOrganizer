package com.orgask.orchestration.charters;

import com.orgask.core.Charter;
import com.orgask.orchestration.charters.Suggestions.Change;
import com.orgask.orchestration.charters.Suggestions.Tried;
import java.util.List;
import java.util.Optional;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.stream.Collectors;

/** Suggested changes and how they did, in words for the person who picks from them. */
public final class SuggestionText {

    /** How much of a long text is shown on each side of a change. */
    private static final int AROUND = 60;

    private SuggestionText() {}

    /** The suggestions a person can pick, in the order of their numbers: better ones first. */
    public static List<Suggestion> offered(Suggestions suggestions) {
        return those(suggestions, Comparison::offered).stream().map(Tried::suggestion).toList();
    }

    public static String of(Suggestions suggestions, String model) {
        List<Tried> offered = those(suggestions, Comparison::offered);
        List<Tried> worse = those(suggestions, comparison -> comparison.verdict() == Verdict.WORSE);
        List<Tried> useless = those(suggestions, comparison -> comparison.verdict() != Verdict.WORSE && comparison.tested() && !comparison.offered());
        List<Tried> untested = those(suggestions, comparison -> comparison.verdict() != Verdict.WORSE && !comparison.tested());
        StringBuilder text = new StringBuilder();
        if (offered.isEmpty()) {
            text.append(suggestions.tried().isEmpty() && suggestions.withoutChange().isEmpty() ? "No change to suggest: what is left to look at needs somebody who knows the company.\n"
                    : "No change to suggest.\n");
        } else {
            text.append(ReviewText.count(offered.size(), "change")).append(" you can make. ")
                    .append(offered.size() == 1 ? "It was" : "Each was").append(" tested on new questions.\n");
        }
        for (int i = 0; i < offered.size(); i++) {
            Tried tried = offered.get(i);
            text.append("\n%d. %s%s".formatted(i + 1, headline(tried), changes(tried)))
                    .append("   ").append(verdict(tried.comparison().verdict())).append(": ").append(aboutTheTopic(tried)).append('\n')
                    .append(gotWorse(tried.comparison()))
                    .append(suggestions.conflicting().contains(tried.suggestion()) ? "     Can't be combined with those above: it changes the same words.\n" : "");
            if (!tried.moved().isEmpty()) {
                text.append("     Now goes to %s, as this change says:\n".formatted(tried.suggestion().owner())).append(quoted(tried.moved()));
            }
        }
        suggestions.together().ifPresent(together -> text.append('\n').append(words(together, offered.size())));
        if (!worse.isEmpty()) {
            text.append("\nTried, but it makes something worse:\n");
            worse.forEach(tried -> text.append("\n   ").append(headline(tried)).append(changes(tried)).append(gotWorse(tried.comparison())));
        }
        if (!useless.isEmpty()) {
            text.append("\nTried, but it improved nothing:\n");
            useless.forEach(tried -> text.append("\n   ").append(headline(tried)).append(changes(tried))
                    .append("     ").append(aboutTheTopic(tried)).append('\n'));
        }
        if (!untested.isEmpty()) {
            text.append("\nNot tested, so not offered:\n");
            untested.forEach(tried -> text.append("\n   ").append(headline(tried)).append(changes(tried)));
        }
        if (!suggestions.withoutChange().isEmpty()) {
            text.append("\nIt found no change for these topics. Run this again, or write it into the charters yourself:\n");
            suggestions.withoutChange().forEach(topic -> text.append("   ").append(whoAnswers(topic.topic(), topic.owner())).append(".\n"));
        }
        if (!suggestions.without().isEmpty()) {
            text.append("\nFor finding%s %s it has no suggestion.\n".formatted(suggestions.without().size() == 1 ? "" : "s",
                    ReviewText.listed(suggestions.without().stream().map(String::valueOf).toList(), "and")));
        }
        if (!suggestions.notChecked().isEmpty()) {
            text.append("\nNot checked:\n");
            suggestions.notChecked().forEach(missing -> text.append("     ").append(missing).append('\n'));
        }
        return text.append("\nUsed ").append(ReviewText.usage(suggestions.used().calls(), suggestions.used().tokens(), model))
                .append(", with the review.").toString();
    }

    private static List<Tried> those(Suggestions suggestions, Predicate<Comparison> which) {
        return suggestions.tried().stream().filter(tried -> which.test(tried.comparison()))
                .sorted((one, other) -> one.comparison().verdict().compareTo(other.comparison().verdict())).toList();
    }

    private static String headline(Tried tried) {
        return "%s. For finding %d.\n".formatted(whoAnswers(tried.suggestion().topic(), tried.suggestion().owner()), tried.suggestion().finding());
    }

    /** What a person decides with it, such as "Refunds: Billing answers". */
    public static String decision(Suggestion suggestion) {
        return whoAnswers(suggestion.topic(), suggestion.owner());
    }

    private static String whoAnswers(String topic, String owner) {
        return "%s: %s answers".formatted(topic.substring(0, 1).toUpperCase() + topic.substring(1), owner);
    }

    private static String verdict(Verdict verdict) {
        return switch (verdict) {
            case BETTER -> "BETTER";
            case CANNOT_TELL -> "CAN'T TELL";
            case WORSE -> "WORSE";
        };
    }

    private static String aboutTheTopic(Tried tried) {
        List<Score> scores = tried.comparison().scores().stream().filter(Score::aboutTopic).toList();
        return scores.isEmpty() ? "there were no new questions about it." : "%s about it went only to %s %s of the time, now %s."
                .formatted(ReviewText.count(scores.size(), "new question"), tried.suggestion().owner(),
                        share(scores, score -> score.only().before()), share(scores, score -> score.only().after()));
    }

    private static String gotWorse(Comparison comparison) {
        StringBuilder text = new StringBuilder();
        if (!comparison.lost().isEmpty()) {
            text.append("     No longer reaches its position:\n").append(quoted(comparison.lost()));
        }
        if (!comparison.gone().isEmpty()) {
            text.append("     The agent's charter no longer has the answer:\n").append(quoted(comparison.gone()));
        }
        if (!comparison.shakier().isEmpty()) {
            // Beyond chance only if it's worse without a lost question.
            boolean chance = comparison.verdict() != Verdict.WORSE || text.length() > 0;
            text.append("     Got worse").append(chance ? ", which can be chance" : "").append(":\n").append(quoted(comparison.shakier()));
        }
        return text.toString();
    }

    private static String words(Suggestions.Together together, int offered) {
        Comparison comparison = together.comparison();
        List<Score> scores = comparison.scores();
        int count = together.suggestions().size();
        String which = count < offered ? count + " of them" : count == 2 ? "Both" : "All " + count;
        return "%s together: %s. %s, before and now:\n".formatted(which, verdict(comparison.verdict()), ReviewText.count(scores.size(), "test question"))
                + "   %s → %s  reached the right position\n".formatted(share(scores, score -> score.right().before()),
                        share(scores, score -> score.right().after()))
                + "   %s → %s  reached nobody else\n".formatted(share(scores, score -> score.only().before()),
                        share(scores, score -> score.only().after()))
                + (comparison.verdict() == Verdict.WORSE ? gotWorse(comparison) + "   Take fewer of them, and review the file again.\n" : "");
    }

    private static String share(List<Score> scores, Function<Score, Double> value) {
        return Math.round(100 * scores.stream().mapToDouble(value::apply).average().orElse(0)) + "%";
    }

    private static String quoted(List<String> questions) {
        return questions.stream().map(question -> "       \"" + question + "\"\n").collect(Collectors.joining());
    }

    // ------------------------------------------------------------------ what changes

    private static String changes(Tried tried) {
        return tried.changes().stream().map(SuggestionText::change).collect(Collectors.joining());
    }

    static String change(Change change) {
        Charter before = change.before();
        Charter after = change.after();
        return part(change.title(), "answers", Optional.of(before.answers()), Optional.of(after.answers()))
                + part(change.title(), "leaves to others", before.leavesToOthers(), after.leavesToOthers())
                + part(change.title(), "knows", before.knows(), after.knows());
    }

    private static String part(String title, String part, Optional<String> before, Optional<String> after) {
        if (before.equals(after)) {
            return "";
        }
        String from = before.map(SuggestionText::oneLine).orElse("");
        String to = after.map(SuggestionText::oneLine).orElse("");
        int same = 0;
        while (same < Math.min(from.length(), to.length()) && from.charAt(same) == to.charAt(same)) {
            same++;
        }
        int sameAtTheEnd = 0;
        while (sameAtTheEnd < Math.min(from.length(), to.length()) - same
                && from.charAt(from.length() - 1 - sameAtTheEnd) == to.charAt(to.length() - 1 - sameAtTheEnd)) {
            sameAtTheEnd++;
        }
        return "     %s, %s\n".formatted(title, part) + (from.isEmpty() ? "" : "       - " + around(from, same, sameAtTheEnd) + "\n")
                + (to.isEmpty() ? "" : "       + " + around(to, same, sameAtTheEnd) + "\n");
    }

    /** The changed words with some of the text around them, cut between words. */
    private static String around(String text, int same, int sameAtTheEnd) {
        int from = same <= AROUND ? 0 : text.indexOf(' ', same - AROUND) + 1;
        int to = sameAtTheEnd <= AROUND ? text.length() : text.lastIndexOf(' ', text.length() - sameAtTheEnd + AROUND);
        from = from > same ? same : from;
        to = to < text.length() - sameAtTheEnd ? text.length() - sameAtTheEnd : to;
        return (from > 0 ? "… " : "") + text.substring(from, to) + (to < text.length() ? " …" : "");
    }

    private static String oneLine(String text) {
        return text.lines().map(String::strip).filter(line -> !line.isEmpty()).collect(Collectors.joining(" / "));
    }
}
