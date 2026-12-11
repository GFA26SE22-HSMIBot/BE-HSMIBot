package com.hsmibot.alert.engine;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class FireSeverityMatrixTest {
    @Test
    void matrixMatchesBusinessRules() {
        assertThat(FireSeverityMatrix.severity(false, false, false)).isEqualTo("NORMAL");
        assertThat(FireSeverityMatrix.severity(false, true, false)).isEqualTo("WARNING");
        assertThat(FireSeverityMatrix.severity(false, false, true)).isEqualTo("WARNING");
        assertThat(FireSeverityMatrix.severity(false, true, true)).isEqualTo("CRITICAL");
        assertThat(FireSeverityMatrix.severity(true, false, false)).isEqualTo("CRITICAL");
        assertThat(FireSeverityMatrix.severity(true, true, false)).isEqualTo("CRITICAL");
        assertThat(FireSeverityMatrix.severity(true, false, true)).isEqualTo("CRITICAL");
        assertThat(FireSeverityMatrix.severity(true, true, true)).isEqualTo("CRITICAL");
    }

    @Test
    void escalationIsMonotonic() {
        assertThat(FireSeverityMatrix.isEscalation("WARNING", "HIGH")).isTrue();
        assertThat(FireSeverityMatrix.isEscalation("HIGH", "CRITICAL")).isTrue();
        assertThat(FireSeverityMatrix.isEscalation("WARNING", "CRITICAL")).isTrue();
        assertThat(FireSeverityMatrix.isEscalation("CRITICAL", "HIGH")).isFalse();
        assertThat(FireSeverityMatrix.isEscalation("HIGH", "WARNING")).isFalse();
        assertThat(FireSeverityMatrix.isEscalation("CRITICAL", "CRITICAL")).isFalse();
    }
}
