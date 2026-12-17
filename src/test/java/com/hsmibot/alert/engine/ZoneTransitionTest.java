package com.hsmibot.alert.engine;

import org.junit.jupiter.api.Test;
import java.time.Duration;
import java.time.Instant;
import static org.assertj.core.api.Assertions.assertThat;

class ZoneTransitionTest {
    private final Instant time = Instant.parse("2026-12-16T07:00:00Z");
    private final ZoneTransition transition = new ZoneTransition(0.05, Duration.ofMillis(500));

    @Test
    void crossesGapAndConfirmsKitchenWithTwoDifferentSamples() {
        assertThat(transition.accept(30L, 0, time)).isNull();
        assertThat(transition.accept(30L, 0, time.plusSeconds(1))).isEqualTo(30L);
        assertThat(transition.accept(null, 0.024, time.plusSeconds(2))).isEqualTo(30L);
        assertThat(transition.accept(29L, 0.035, time.plusSeconds(3))).isEqualTo(30L);
        assertThat(transition.accept(29L, 0.035, time.plusSeconds(3))).isEqualTo(30L);
        assertThat(transition.accept(29L, 0.08, time.plusSeconds(4))).isEqualTo(29L);
    }

    @Test
    void dropsTheZoneAfterTwoSecondsOrWhenLeavingTolerance() {
        transition.accept(30L, 0, time);
        transition.accept(30L, 0, time.plusSeconds(1));
        assertThat(transition.accept(null, 0.024, time.plusSeconds(2))).isEqualTo(30L);
        assertThat(transition.accept(null, 0.024, time.plusSeconds(3))).isEqualTo(30L);
        assertThat(transition.accept(null, 0.024, time.plusSeconds(4))).isNull();
        transition.accept(29L, 0, time.plusSeconds(5));
        transition.accept(29L, 0, time.plusSeconds(6));
        assertThat(transition.accept(null, 0.051, time.plusSeconds(7))).isNull();
    }
}
