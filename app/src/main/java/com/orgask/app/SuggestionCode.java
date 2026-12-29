package com.orgask.app;

import com.orgask.orchestration.charters.Edit;
import com.orgask.orchestration.charters.Suggestion;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.stream.Collectors;

/**
 * Suggestions as one word, for the way from {@code charters suggest} to {@code charters apply}: in between a person picks,
 * and the container is gone. It isn't a secret and proves nothing. Applying checks everything again.
 */
final class SuggestionCode {

    // Separators that no charter contains: the review turns control characters into spaces.
    private static final String FIELD = "\u001f";
    private static final String EDIT = "\u001e";
    private static final String SUGGESTION = "\u001d";

    private SuggestionCode() {}

    static String of(List<Suggestion> suggestions) {
        String text = suggestions.stream().map(suggestion -> suggestion.edits().stream()
                .map(edit -> String.join(FIELD, edit.title(), edit.part().name(), edit.remove(), edit.add()))
                .collect(Collectors.joining(EDIT))).collect(Collectors.joining(SUGGESTION));
        return Base64.getUrlEncoder().withoutPadding().encodeToString(text.getBytes(StandardCharsets.UTF_8));
    }

    /** @throws IllegalArgumentException if it isn't one of these codes */
    static List<Suggestion> read(String code) {
        String text = new String(Base64.getUrlDecoder().decode(code), StandardCharsets.UTF_8);
        return Arrays.stream(text.split(SUGGESTION)).map(suggestion -> new Suggestion(0, "", "",
                Arrays.stream(suggestion.split(EDIT)).map(SuggestionCode::edit).toList())).toList();
    }

    private static Edit edit(String text) {
        String[] fields = text.split(FIELD, -1);
        if (fields.length != 4) {
            throw new IllegalArgumentException("not a code");
        }
        return new Edit(fields[0], Edit.Part.valueOf(fields[1]), fields[2], fields[3]);
    }
}
