package com.orgask.orchestration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.orgask.core.SensitivityLabel;
import java.util.List;
import org.junit.jupiter.api.Test;

/** A claim carries only the sensitivity categories the database accepts (V4, claims_categories_check). */
class ClaimDraftTest {

    @Test
    void everySensitivityCategoryIsAccepted() {
        ClaimDraft claim = new ClaimDraft("Text", SensitivityLabel.INTERNAL, ClaimDraft.CATEGORIES, List.of(), List.of());

        assertThat(claim.categories()).isNotEmpty().containsExactlyElementsOf(ClaimDraft.CATEGORIES);
    }

    @Test
    void anythingElseIsRefusedBeforeItReachesTheDatabase() {
        assertThatThrownBy(() -> new ClaimDraft("Text", SensitivityLabel.INTERNAL, List.of("hr", "security"),
                List.of(), List.of()))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("security");
    }
}
