package com.orgask.app;

import com.orgask.orchestration.charters.Suggestion;
import com.orgask.orchestration.charters.SuggestionText;
import com.orgask.orchestration.charters.Suggestions;
import com.orgask.setup.CharterChange.Tests;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

/**
 * What {@code charters suggest} offers, for the way to {@code charters apply}: in between a person picks, and the container is gone.
 * As one word it isn't a secret and proves nothing. Applying checks every edit again.
 *
 * @param together the largest part of them that fits together, if there are at least two
 */
record Offer(List<Offered> offered, Optional<Together> together) {

    record Offered(Suggestion suggestion, Tests tests) {}

    /** @param numbers counted from 1, as a person sees them */
    record Together(List<Integer> numbers, Tests tests) {}

    private static final JsonMapper JSON = JsonMapper.builder().build();

    /** @param model the one that chose whom to ask */
    static Offer of(Suggestions suggestions, String model) {
        List<Suggestion> offered = SuggestionText.offered(suggestions);
        return new Offer(offered.stream().map(one -> suggestions.tried().stream().filter(tried -> tried.suggestion().equals(one)).findFirst().orElseThrow())
                .map(tried -> new Offered(tried.suggestion(), Measured.of(tried.suggestion().topic(), tried.comparison(), model))).toList(),
                suggestions.together().map(together -> new Together(together.suggestions().stream().map(one -> offered.indexOf(one) + 1).toList(),
                        Measured.of(together.suggestions().stream().map(Suggestion::topic).distinct().collect(Collectors.joining(", ")),
                                together.comparison(), model))));
    }

    /** What is known about these: common numbers if they were tested together, otherwise those of each. That test can lack all its questions. */
    List<Tests> tests(List<Integer> numbers) {
        return together.filter(all -> all.tests().questions() > 0).filter(all -> new HashSet<>(all.numbers()).equals(new HashSet<>(numbers))).map(all -> List.of(all.tests()))
                .orElseGet(() -> numbers.stream().map(number -> offered.get(number - 1).tests()).toList());
    }

    List<Integer> all() {
        return IntStream.rangeClosed(1, offered.size()).boxed().toList();
    }

    static String code(Offer offer) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(JSON.writeValueAsString(offer).getBytes(StandardCharsets.UTF_8));
    }

    /** @throws IllegalArgumentException if it isn't one of these codes */
    static Offer read(String code) {
        try {
            Offer offer = JSON.readValue(new String(Base64.getUrlDecoder().decode(code), StandardCharsets.UTF_8), Offer.class);
            if (offer == null || offer.offered() == null || offer.together() == null) {
                throw new IllegalArgumentException("not a code");
            }
            return offer;
        } catch (JacksonException e) {
            throw new IllegalArgumentException("not a code", e);
        }
    }
}
