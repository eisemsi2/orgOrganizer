package com.orgask.orchestration;

import com.orgask.core.SensitivityLabel;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * A claim before it is stored: the unit of labelling and provenance.
 *
 * @param sources       where the claim comes from, e.g. {@code {"type": "human", "userId": "..."}}
 * @param derivedFrom   ids of the child claims this claim was aggregated from
 * @param answersQuestion whether it answers the question, or is true but about something else and shown under
 *                      "Also said" (#29)
 */
public record ClaimDraft(
        String text,
        SensitivityLabel label,
        List<String> categories,
        List<Map<String, String>> sources,
        List<UUID> derivedFrom,
        boolean answersQuestion) {

    /**
     * The kinds of sensitive data a claim can be marked as containing (glossary: sensitivity label). Category
     * restrictions (FR-D7) will act on them. Must match {@code claims_categories_check} in migration V4.
     */
    public static final List<String> CATEGORIES = List.of("pii", "hr", "compensation", "health", "financial", "legal");

    public ClaimDraft {
        Objects.requireNonNull(text, "text");
        Objects.requireNonNull(label, "label");
        categories = List.copyOf(categories);
        for (String category : categories) {
            if (!CATEGORIES.contains(category)) {
                throw new IllegalArgumentException("unknown sensitivity category '" + category + "'");
            }
        }
        sources = List.copyOf(sources);
        derivedFrom = List.copyOf(derivedFrom);
    }

    /** A claim that answers the question. */
    public ClaimDraft(String text, SensitivityLabel label, List<String> categories, List<Map<String, String>> sources,
            List<UUID> derivedFrom) {
        this(text, label, categories, sources, derivedFrom, true);
    }
}
