package com.orgask.orchestration;

import com.orgask.core.SensitivityLabel;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/** A claim as stored in a submitted response. */
public record StoredClaim(UUID id, String text, SensitivityLabel label, List<String> categories) {

    public StoredClaim {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(text, "text");
        Objects.requireNonNull(label, "label");
        categories = List.copyOf(categories);
    }
}
