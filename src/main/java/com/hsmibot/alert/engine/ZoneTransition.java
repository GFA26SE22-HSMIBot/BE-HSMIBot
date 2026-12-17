package com.hsmibot.alert.engine;

import java.time.Duration;
import java.time.Instant;

/** Stabilizes display and alert labels without changing the map or navigation policies. */
final class ZoneTransition {
    private static final Duration TRANSITION_WINDOW = Duration.ofSeconds(2);
    private final double boundaryTolerance;
    private final Duration confirmationTime;
    private Long current;
    private Long candidate;
    private Instant candidateSince;
    private Instant lastInside;
    private Instant lastSample;

    ZoneTransition(double boundaryTolerance, Duration confirmationTime) {
        this.boundaryTolerance = boundaryTolerance;
        this.confirmationTime = confirmationTime;
    }

    Long accept(Long containing, double distanceToCurrent, Instant at) {
        if (lastSample != null && !at.isAfter(lastSample)) return current;
        if (lastSample != null && at.isAfter(lastSample.plus(TRANSITION_WINDOW))) reset();
        lastSample = at;
        if (containing != null && (containing.equals(current) || containing.equals(candidate)
                && !at.isBefore(candidateSince.plus(confirmationTime)))) {
            current = containing;
            lastInside = at;
            candidate = null;
            candidateSince = null;
            return current;
        }
        if (!java.util.Objects.equals(candidate, containing)) {
            candidate = containing;
            candidateSince = containing == null ? null : at;
        }
        if (current != null && (distanceToCurrent > boundaryTolerance
                || at.isAfter(lastInside.plus(TRANSITION_WINDOW)))) current = null;
        return current;
    }

    Long current() { return current; }

    void reset() {
        current = candidate = null;
        lastInside = lastSample = candidateSince = null;
    }
}
