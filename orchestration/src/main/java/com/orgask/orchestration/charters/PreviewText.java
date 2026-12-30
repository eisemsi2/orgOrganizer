package com.orgask.orchestration.charters;

import com.orgask.orchestration.charters.Preview.Does;
import com.orgask.orchestration.charters.Preview.Gap;
import com.orgask.orchestration.charters.Preview.Outcome;
import com.orgask.orchestration.charters.Preview.Stop;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;

/** {@link Preview} as text for a terminal. */
public final class PreviewText {

    private PreviewText() {}

    public static String of(Preview preview, String model) {
        List<String> parts = new ArrayList<>();
        parts.add("\"" + preview.question() + "\"");
        parts.add(tree(preview));
        Outcome most = preview.outcomes().getFirst();
        if (preview.outcomes().size() > 1) {
            parts.add("Not always the same:\n" + preview.outcomes().stream()
                    .map(outcome -> "     %d of %d  %s".formatted(outcome.times(), preview.runs(), who(outcome))).collect(Collectors.joining("\n")));
        } else {
            parts.add(most.asked().isEmpty() ? "Nobody would be asked, so the question stays without an answer." : "Always the same: " + who(most) + ".");
        }
        if (!preview.gaps().isEmpty()) {
            parts.add("Left out on the way:\n" + preview.gaps().entrySet().stream().map(gap -> "     %s %s (%d of %d)".formatted(gap.getKey().title(),
                    words(gap.getKey()), gap.getValue(), preview.runs())).collect(Collectors.joining("\n")));
        }
        parts.add((preview.outcomes().size() == 1 ? "Why" : "Why it went to " + who(most)) + ", in the router's words:\n" + preview.stops().stream()
                .filter(stop -> stop.reason().isPresent()).map(stop -> "     " + stop.title() + ": " + Reviewer.clean(stop.reason().orElseThrow()).replaceFirst("^LLM router: ", ""))
                .collect(Collectors.joining("\n")));
        parts.add("Used " + ReviewText.usage(preview.used().calls(), preview.used().tokens(), model) + ".");
        return String.join("\n\n", parts);
    }

    private static String tree(Preview preview) {
        int titles = preview.stops().stream().mapToInt(stop -> 2 * stop.level() + stop.title().length()).max().orElse(0) + 4;
        return preview.stops().stream().map(stop -> {
            String title = "  ".repeat(stop.level()) + stop.title();
            return title + " ".repeat(titles - title.length()) + stop.seen() + " of " + preview.runs() + does(stop);
        }).collect(Collectors.joining("\n"));
    }

    private static String does(Stop stop) {
        return stop.does().isEmpty() ? "" : "   " + stop.does().entrySet().stream()
                .map(one -> words(one.getKey()) + (one.getValue() == stop.seen() ? "" : " (" + ReviewText.count(one.getValue(), "time") + ")"))
                .collect(Collectors.joining(", "));
    }

    private static String words(Does does) {
        return switch (does) {
            case AGENT_ANSWERS -> "an agent answers";
            case AGENT_DRAFTS -> "an agent drafts, and the holder checks it";
            case HOLDER_IS_ASKED -> "the holder is asked";
            case NOBODY_THERE -> "nobody holds it, so nobody answers";
            case TURNS_IT_DOWN -> "turns it down";
        };
    }

    private static String words(Gap gap) {
        return gap.limit() ? gap.text() : "doesn't pass on " + (gap.text().isEmpty() ? "a part that the router didn't quote" : "\"" + gap.text() + "\"");
    }

    private static String who(Outcome outcome) {
        return outcome.asked().isEmpty() ? "nobody" : ReviewText.listed(outcome.asked(), "and");
    }
}
