package com.hsmibot.support;

import java.time.*;
import java.util.concurrent.atomic.AtomicReference;

/** System UTC plus an offset a test moves forward, so deadlines pass without rewriting stored rows. */
public final class OffsetClock extends Clock {
    private final AtomicReference<Duration> offset = new AtomicReference<>(Duration.ZERO);
    public void advance(Duration by) { offset.updateAndGet(current -> current.plus(by)); }
    public void reset() { offset.set(Duration.ZERO); }
    @Override public ZoneId getZone() { return ZoneOffset.UTC; }
    @Override public Clock withZone(ZoneId zone) { return this; }
    @Override public Instant instant() { return Instant.now().plus(offset.get()); }
}
