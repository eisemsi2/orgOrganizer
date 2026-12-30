package com.orgask.orchestration.charters;

import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;

/** Added facts in words, for the person who gave them. */
public final class FactsText {

    private FactsText() {}

    public static String of(Facts.Added added, String model) {
        List<String> parts = new ArrayList<>();
        parts.add("From your words:\n\n" + added.changes().stream().map(SuggestionText::change).collect(Collectors.joining()).stripTrailing());
        if (added.checked() > 0) {
            parts.add("Asked again: %d of %s can be answered from the charter now.".formatted(added.checked() - added.without().size(),
                    ReviewText.count(added.checked(), "question")) + (added.without().isEmpty() ? "" : " Still not:\n" + added.without().stream()
                            .map(one -> "     %s: \"%s\"".formatted(one.title(), one.question())).collect(Collectors.joining("\n"))));
        }
        if (!added.notChecked().isEmpty()) {
            parts.add("Not checked:\n" + added.notChecked().stream().map("     "::concat).collect(Collectors.joining("\n")));
        }
        parts.add("Used " + ReviewText.usage(added.used().calls(), added.used().tokens(), model) + ".");
        return String.join("\n\n", parts);
    }
}
