package com.orgask.orchestration.charters;

import static org.assertj.core.api.Assertions.assertThat;

import com.orgask.llm.PromptText;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * A scripted router: a question goes to every report whose "answers" has a word of the question, unless the topic is left to
 * others there. So a changed charter really changes where questions go.
 */
final class ByWords {

    static final Pattern QUESTION = Pattern.compile("<question>(.*?)</question>");
    static final Pattern POSITION = Pattern.compile("<(?:node id=\"[^\"]*\"|position) title=\"([^\"]+)\"");
    private static final Pattern REPORT = Pattern.compile("<report id=\"([^\"]+)\" title=\"([^\"]+)\">([^<]*)</report>");

    private ByWords() {}

    static Map<String, Object> route(String input) {
        String question = first(QUESTION, input);
        List<Map<String, Object>> targets = REPORT.matcher(input).results().filter(report -> answers(report.group(3), question))
                .map(report -> Map.<String, Object>of("nodeId", report.group(1), "question", PromptText.unescape(question))).toList();
        return Map.of("action", !targets.isEmpty() ? "delegate" : first(POSITION, input).equals("CEO") ? "decline" : "ask_holder",
                "targets", targets, "reason", "scripted", "notAsked", List.of());
    }

    static boolean answers(String charter, String question) {
        Set<String> words = words(question);
        String[] parts = charter.toLowerCase().split("knows: ")[0].split("leaves to others: ");
        return words(parts[0]).stream().anyMatch(words::contains) && (parts.length == 1 || words(parts[1]).stream().noneMatch(words::contains));
    }

    static Set<String> words(String text) {
        return Arrays.stream(text.toLowerCase().split("\\W+")).collect(Collectors.toSet());
    }

    static String first(Pattern pattern, String input) {
        Matcher matcher = pattern.matcher(input);
        assertThat(matcher.find()).as(pattern + " in " + input).isTrue();
        return matcher.group(1);
    }
}
