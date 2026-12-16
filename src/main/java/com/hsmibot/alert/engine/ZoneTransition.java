package com.hsmibot.alert.engine;

import java.time.Duration;
import java.time.Instant;

/** Stabilizes display and alert labels without changing the map or navigation policies. */
final class ZoneTransition {
    private static final double BOUNDARY_TOLERANCE_METERS = 0.05;
    private static final Duration TRANSITION_WINDOW = Duration.ofSeconds(2);
    private Long current;
    private Long candidate;
    private Instant lastInside;
    private Instant lastSample;

    Long accept(Long containing, double distanceToCurrent, Instant at) {
        if (lastSample != null && !at.isAfter(lastSample)) return current;
        if (lastSample != null && at.isAfter(lastSample.plus(TRANSITION_WINDOW))) reset();
        lastSample = at;
        if (containing != null && (containing.equals(current) || containing.equals(candidate))) {
            current = containing;
            lastInside = at;
            candidate = null;
            return current;
        }
        candidate = containing;
        if (current != null && (distanceToCurrent > BOUNDARY_TOLERANCE_METERS
                || at.isAfter(lastInside.plus(TRANSITION_WINDOW)))) current = null;
        return current;
    }

    Long current() { return current; }

    void reset() {
        current = candidate = null;
        lastInside = lastSample = null;
    }
}
