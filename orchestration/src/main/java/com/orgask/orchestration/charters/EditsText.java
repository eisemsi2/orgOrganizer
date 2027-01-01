package com.orgask.orchestration.charters;

import com.orgask.orchestration.charters.Edits.Moved;
import java.util.List;
import java.util.function.Function;
import java.util.stream.Collectors;

/** {@link Edits} in words for the person who made them. */
public final class EditsText {

    /** Of questions that are no problem. What got worse is always named. */
    private static final int EXAMPLES = 3;

    private EditsText() {}

    /** @param since the change before the edits */
    public static String of(Edits edits, int since) {
        Comparison comparison = edits.comparison();
        List<Score> scores = comparison.scores();
        StringBuilder text = new StringBuilder("Your edits by hand since change %d: %s\n\n".formatted(since, ReviewText.listed(edits.titles(), "and")));
        if (edits.tested()) {
            int claimed = edits.contested().size();
            long about = claimed + scores.stream().filter(Score::aboutTopic).count();
            text.append("   %s: %s, %s of them about what you edited.%s With the charters before and now:\n".formatted(
                            SuggestionText.verdict(comparison.verdict()), ReviewText.count(scores.size(), "test question"), about == 0 ? "none" : about,
                            claimed == 0 ? "" : " Those that another charter claims as well (%d) don't make it better.".formatted(claimed)))
                    .append(line(scores, Score::right, "reached the right position")).append(line(scores, Score::only, "reached nobody else"))
                    .append(line(scores.stream().filter(score -> score.answered().isPresent()).toList(), score -> score.answered().orElseThrow(),
                            "of those for agents have their answer in the charter"))
                    .append(SuggestionText.gotWorse(comparison));
            text.append(byPosition(edits.moved(), "Now goes to %s, as the charters say:")).append(byPosition(edits.contested(), "%s answers this as well, by its charter:"));
            if (comparison.verdict() == Verdict.WORSE) {
                text.append("   If you wanted that, leave it as it is.\n");
            }
        } else {
            text.append("   Not tested, because there was no question that the charters before and now could be compared with.\n");
        }
        if (!edits.notChecked().isEmpty()) {
            text.append("   Not checked:\n");
            edits.notChecked().forEach(missing -> text.append("     ").append(missing).append('\n'));
        }
        if (!edits.complete() && !edits.settled()) {
            text.append("   Part of this test is missing, so the next run does it again.\n");
        }
        return text.toString();
    }

    private static String byPosition(List<Moved> questions, String headline) {
        return questions.stream().map(Moved::to).distinct().map(title -> {
            List<String> all = questions.stream().filter(one -> one.to().equals(title)).map(Moved::question).toList();
            return "     " + headline.formatted(title) + "\n" + SuggestionText.quoted(all.stream().limit(EXAMPLES).toList())
                    + (all.size() > EXAMPLES ? "       and %d more\n".formatted(all.size() - EXAMPLES) : "");
        }).collect(Collectors.joining());
    }

    private static String line(List<Score> scores, Function<Score, Score.Pair> value, String what) {
        return scores.isEmpty() ? "" : "   %s → %s  %s\n".formatted(SuggestionText.share(scores, score -> value.apply(score).before()),
                SuggestionText.share(scores, score -> value.apply(score).after()), what);
    }
}
