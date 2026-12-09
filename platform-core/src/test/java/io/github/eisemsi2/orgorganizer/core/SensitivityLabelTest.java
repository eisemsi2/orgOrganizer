package io.github.eisemsi2.orgorganizer.core;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;

class SensitivityLabelTest {

    @Test
    void ordersFromLeastToMostRestrictive() {
        assertThat(SensitivityLabel.RESTRICTED.isAtLeast(SensitivityLabel.CONFIDENTIAL)).isTrue();
        assertThat(SensitivityLabel.INTERNAL.isAtLeast(SensitivityLabel.CONFIDENTIAL)).isFalse();
    }

    @Test
    void strictestOfNoneIsPublic() {
        assertThat(SensitivityLabel.strictest(List.of())).isEqualTo(SensitivityLabel.PUBLIC);
    }

    @Test
    void strictestPicksTheMostRestrictive() {
        assertThat(SensitivityLabel.strictest(List.of(SensitivityLabel.INTERNAL, SensitivityLabel.RESTRICTED,
                SensitivityLabel.PUBLIC))).isEqualTo(SensitivityLabel.RESTRICTED);
    }

    @Test
    void roundTripsDatabaseValues() {
        for (SensitivityLabel label : SensitivityLabel.values()) {
            assertThat(SensitivityLabel.fromDbValue(label.dbValue())).isEqualTo(label);
        }
        assertThat(SensitivityLabel.CONFIDENTIAL.dbValue()).isEqualTo("confidential");
    }
}
