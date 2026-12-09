package io.github.eisemsi2.orgorganizer.core;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class Uuid7Test {

    @Test
    void hasVersion7AndRfcVariant() {
        UUID uuid = Uuid7.generate();
        assertThat(uuid.version()).isEqualTo(7);
        assertThat(uuid.variant()).isEqualTo(2);
    }

    @Test
    void embedsTheTimestamp() {
        Instant now = Instant.parse("2026-12-09T10:15:30.123Z");
        UUID uuid = Uuid7.generate(Clock.fixed(now, ZoneOffset.UTC));
        assertThat(Uuid7.epochMillis(uuid)).isEqualTo(now.toEpochMilli());
    }

    @Test
    void sortsByCreationTime() {
        UUID earlier = Uuid7.fromEpochMillis(1_000_000L);
        UUID later = Uuid7.fromEpochMillis(1_000_001L);
        assertThat(earlier.toString()).isLessThan(later.toString());
    }

    @Test
    void rejectsNonVersion7Uuids() {
        assertThatThrownBy(() -> Uuid7.epochMillis(UUID.randomUUID()))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
