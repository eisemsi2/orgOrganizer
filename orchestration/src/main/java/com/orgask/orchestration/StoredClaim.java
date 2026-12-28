package com.orgask.orchestration;

import com.orgask.core.SensitivityLabel;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * A claim as stored in a submitted response.
 *
 * @param answersQuestion false for a claim shown under "Also said": true, but not an answer to its question (#29)
 */
public record StoredClaim(UUID id, String text, SensitivityLabel label, List<String> categories,
        boolean answersQuestion) {

    public StoredClaim {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(text, "text");
        Objects.requireNonNull(label, "label");
        categories = List.copyOf(categories);
    }

    /** A claim that answers its question. */
    public StoredClaim(UUID id, String text, SensitivityLabel label, List<String> categories) {
        this(id, text, label, categories, true);
    }
}
