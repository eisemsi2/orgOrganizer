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
 */
public record ClaimDraft(
        String text,
        SensitivityLabel label,
        List<String> categories,
        List<Map<String, String>> sources,
        List<UUID> derivedFrom) {

    public ClaimDraft {
        Objects.requireNonNull(text, "text");
        Objects.requireNonNull(label, "label");
        categories = List.copyOf(categories);
        sources = List.copyOf(sources);
        derivedFrom = List.copyOf(derivedFrom);
    }
}
