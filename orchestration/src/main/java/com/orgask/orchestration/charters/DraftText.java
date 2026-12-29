package com.orgask.orchestration.charters;

import com.orgask.orchestration.charters.Suggestions.Change;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;

/** Drafted charters in words, for the person who said what is in them. */
public final class DraftText {

    private DraftText() {}

    public static String of(Draft draft, String model) {
        List<String> parts = new ArrayList<>();
        if (!draft.changes().isEmpty()) {
            parts.add("From your words:\n\n" + draft.changes().stream().map(SuggestionText::change).collect(Collectors.joining()).stripTrailing());
        }
        if (draft.changes().stream().anyMatch(change -> namesAnother(change, draft))) {
            parts.add("Whoever has reports also names what those answer. Otherwise questions don't get there.");
        }
        if (!draft.leftOut().isEmpty()) {
            parts.add("Not in the charter:\n" + draft.leftOut().stream().flatMap(some -> some.words().stream()
                    .map(words -> "     %s: \"%s\"".formatted(some.title(), words))).collect(Collectors.joining("\n")));
        }
        if (!draft.asSaid().isEmpty()) {
            parts.add("As you wrote it, because it couldn't be sorted into parts: " + ReviewText.listed(draft.asSaid(), "and") + ".");
        }
        if (!draft.blocked().isEmpty()) {
            parts.add("These questions won't get there. Change one of the two charters:\n" + draft.blocked().stream()
                    .map(some -> "     %s leaves \"%s\" to others, but %s below it answers that.".formatted(some.manager(), some.topic(),
                            some.owner())).collect(Collectors.joining("\n")));
        }
        if (!draft.without().isEmpty()) {
            parts.add("Still without a charter, because nobody said what they answer: " + ReviewText.listed(draft.without(), "and") + ".");
        }
        if (draft.used().calls() > 0) {
            parts.add("Used " + ReviewText.usage(draft.used().calls(), draft.used().tokens(), model) + ".");
        }
        return String.join("\n\n", parts);
    }

    private static boolean namesAnother(Change change, Draft draft) {
        return draft.changes().stream().anyMatch(other -> change.after().answers().contains(" (" + other.title() + ")"));
    }
}
