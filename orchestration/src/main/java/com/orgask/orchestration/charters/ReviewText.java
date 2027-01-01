package com.orgask.orchestration.charters;

import com.orgask.llm.TokenUsage;
import java.util.List;
import java.util.Locale;
import java.util.stream.Collectors;

/** An estimate or a review, in words for the person who set up the org. */
public final class ReviewText {

    /** List price in cents per million tokens, December 2026. Other models' prices aren't guessed. */
    private static final String PRICED_MODEL = "muse-ember-1.1";
    private static final double CENTS_IN = 7;
    private static final double CENTS_OUT = 35;
    /** Measured: 16 calls at once, about 3 seconds each. */
    private static final double CALLS_PER_MINUTE = 320;

    private ReviewText() {}

    /** @param provider the host that gets the charters */
    public static String of(Estimate estimate, String model, String provider) {
        return String.format(Locale.ROOT, """
                %s, about %d test questions. Nobody in your company is asked.
                Your charters go to your model provider, %s.
                About %s.
                %sIf several positions get the same questions, you may be asked who should answer them.
                If other words can fix something, it suggests at most %d changes and tests them. Each adds about %s.
                It stops at %,d calls. Takes about %s, and %s more with changes.""", count(estimate.positions(), "position"),
                estimate.questions(), provider, usage(tens(estimate.calls()), estimate.tokens(), model), edits(estimate, model), Suggester.MOST,
                usage(tens(estimate.callsPerSuggestion()), estimate.tokensPerSuggestion(), model),
                estimate.mostCallsWithSuggestions(), minutes(estimate.calls() + estimate.edits().map(Estimate.ForEdits::calls).orElse(0)), minutes(estimate.callsPerSuggestion() * 3));
    }

    private static String edits(Estimate estimate, String model) {
        return estimate.edits().map(edits -> """
                You edited %s by hand. It compares that with the charter%s from before, so the old text goes to your model provider, too.
                It adds about %s.
                """.formatted(listed(edits.titles(), "and"), edits.titles().size() == 1 ? "" : "s", usage(tens(edits.calls()), edits.tokens(), model))).orElse("");
    }

    private static long tens(int calls) {
        return Math.max(10, Math.round(calls / 10.0) * 10);
    }

    private static String minutes(int calls) {
        int minutes = Math.max(1, (int) Math.round(calls / CALLS_PER_MINUTE));
        return minutes == 1 ? "a minute" : minutes + " minutes";
    }

    public static String of(Review review, String model) {
        StringBuilder text = new StringBuilder(count(review.questions(), "test question")).append(". Nobody was asked.\n");
        if (review.questions() > 0) {
            text.append('\n').append(percent(review.right())).append("  reached the right position\n")
                    .append(percent(review.only())).append("  reached nobody else\n");
            review.hasAnswer().ifPresent(share ->
                    text.append(percent(share)).append("  of those for agents have their answer in the charter\n"));
            text.append("\nThe questions are new in every review, so compare what it finds, not these numbers.\n\n")
                    .append(table(review.positions()));
        }
        text.append('\n').append(review.findings().isEmpty() ? "Nothing to look at.\n"
                : count(review.findings().size(), "thing") + " to look at\n");
        int number = 1;
        for (Finding finding : review.findings()) {
            text.append("\n%d. %s".formatted(number++, words(finding)));
        }
        if (!review.setAside().isEmpty()) {
            text.append("\nNot counted, because they need several positions:\n").append(quoted(review.setAside()));
        }
        if (!review.notChecked().isEmpty()) {
            text.append("\nNot checked:\n");
            review.notChecked().forEach(missing -> text.append("     ").append(missing).append('\n'));
        }
        return text.append("\nUsed ").append(usage(review.used().calls(), review.used().tokens(), model)).append('.').toString();
    }

    private static String table(List<Review.PositionResult> positions) {
        int width = positions.stream().mapToInt(position -> position.title().length()).max().orElse(0);
        String row = "  %-" + width + "s  %9s  %10s  %11s  %s";
        return row.formatted("", "questions", "reached it", "nobody else", "also went to") + "\n" + positions.stream()
                .map(position -> row.formatted(position.title(), position.questions(),
                        position.questions() == 0 ? "" : percent(position.reached()).strip(),
                        position.questions() == 0 ? "" : percent(position.only()).strip(),
                        String.join(", ", position.alsoWentTo())).stripTrailing() + "\n")
                .collect(Collectors.joining());
    }

    private static String words(Finding finding) {
        return switch (finding) {
            case Finding.Overlap overlap -> listed(overlap.titles(), "or") + ": who should answer?\n"
                    + overlap.questions().stream().map(ReviewText::shared).collect(Collectors.joining())
                    + "   Decide who does. In the charters of the others, add the topic to \"leaves to others\".\n";
            case Finding.Unnamed unnamed -> ("The charter of %s doesn't name these topics clearly, so the questions get "
                    + "stuck.\n").formatted(unnamed.title())
                    + unnamed.questions().stream().map(one -> quoted(one.question())
                            + "        meant for %s, didn't get there %d of %d times\n".formatted(one.owner(), one.times(),
                                    one.runs())).collect(Collectors.joining())
                    + "   Name the topics under \"answers\". Whoever has reports also has to name what those answer.\n";
            case Finding.AgentCannotAnswer agent -> "The agent of %s can't answer these from its charter.\n".formatted(agent.title())
                    + quoted(agent.questions()) + "   Add the facts to \"knows\", or let a person answer.\n";
            case Finding.TooThin thin -> "The charter of %s names nothing that somebody could ask about.\n".formatted(thin.title())
                    + "   Say in \"answers\" what people come to this position for.\n";
            case Finding.DifferentFacts facts -> "%s and %s say different things.\n".formatted(facts.one(), facts.other())
                    + "     %s: \"%s\"\n     %s: \"%s\"\n".formatted(facts.one(), facts.quoteOne(), facts.other(), facts.quoteOther())
                    + "   Keep the fact in one charter only.\n";
            case Finding.KeptByManager kept -> "%s keeps questions that a position below should answer.\n".formatted(kept.manager())
                    + kept.questions().stream().map(one -> quoted(one.question()) + "        meant for %s, kept %d of %d times\n"
                            .formatted(one.owner(), one.times(), one.runs())).collect(Collectors.joining())
                    + "   Keep these topics in its \"answers\", each with who answers it, like \"refunds (Billing)\".\n";
            case Finding.Vacant vacant -> "Nobody holds %s.\n".formatted(listed(vacant.titles(), "or"))
                    + "   Questions that go there get no answer.\n";
            case Finding.TooDeep deep -> "Questions asked at the top don't get as far as %s.\n".formatted(String.join(", ", deep.titles()))
                    + "   They are passed on at most %s down.\n".formatted(count(deep.limit(), "level"));
        };
    }

    private static String shared(Finding.Shared shared) {
        String wentTo = listed(shared.wentTo().entrySet().stream()
                .map(other -> "%s (%d of %d times)".formatted(other.getKey(), other.getValue(), shared.runs())).toList(), "and");
        return quoted(shared.question()) + (shared.instead() ? "        meant for %s, went to %s instead\n"
                : "        meant for %s, also went to %s\n").formatted(shared.owner(), wentTo);
    }

    /** "A", "A or B", "A, B or C". */
    static String listed(List<String> words, String last) {
        return words.size() == 1 ? words.getFirst()
                : String.join(", ", words.subList(0, words.size() - 1)) + " " + last + " " + words.getLast();
    }

    private static String quoted(List<String> questions) {
        return questions.stream().map(ReviewText::quoted).collect(Collectors.joining());
    }

    private static String quoted(String question) {
        return "     \"" + question + "\"\n";
    }

    static boolean isPriced(String model) {
        return model.equals(PRICED_MODEL);
    }

    static String usage(long calls, TokenUsage tokens, String model) {
        double cents = (tokens.inputTokens() * CENTS_IN + tokens.outputTokens() * CENTS_OUT) / 1_000_000;
        String price = !isPriced(model) ? "" : cents < 0.1 ? ", less than 0.1 cents"
                : String.format(Locale.ROOT, ", about %.1f cents", cents);
        return String.format(Locale.ROOT, "%,d call%s to %s: %,d tokens in and %,d out", calls, calls == 1 ? "" : "s", model,
                rounded(tokens.inputTokens()), rounded(tokens.outputTokens())) + price;
    }

    /** To thousands, and small numbers to hundreds. */
    private static long rounded(long tokens) {
        return tokens < 1000 ? (tokens + 99) / 100 * 100 : Math.round(tokens / 1000.0) * 1000;
    }

    private static String percent(double share) {
        return "%6s".formatted(Math.round(share * 100) + "%");
    }

    static String count(int number, String what) {
        return number + " " + what + (number == 1 ? "" : "s");
    }
}
