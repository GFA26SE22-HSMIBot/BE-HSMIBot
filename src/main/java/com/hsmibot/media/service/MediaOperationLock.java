package com.hsmibot.media.service;

import org.springframework.stereotype.Component;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Supplier;
import java.util.Collection;
import java.util.ArrayList;
import java.util.concurrent.ConcurrentHashMap;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.HashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/** Per-Media mutex for a single Backend process; the exclusive media-root lock is also required. */
@Component
public final class MediaOperationLock {
    private static final class Entry {
        final ReentrantLock lock = new ReentrantLock(true);
        int references;
    }
    private record Held(long id, Entry entry) {}
    private final ConcurrentHashMap<Long, Entry> entries = new ConcurrentHashMap<>();
    private final Object streamMonitor = new Object();
    private final HashMap<Long, Integer> activeStreams = new HashMap<>();

    /** Register while the Media mutex is held; close may run on the HTTP streaming thread. */
    public InputStream guardStream(long id, InputStream input) {
        if (!heldByCurrentThread(id)) throw new IllegalStateException("Media mutex required before opening a stream");
        synchronized (streamMonitor) { activeStreams.merge(id, 1, Integer::sum); }
        return new FilterInputStream(input) {
            private final AtomicBoolean closed = new AtomicBoolean();
            @Override public void close() throws IOException {
                if (!closed.compareAndSet(false, true)) return;
                try { super.close(); }
                finally {
                    synchronized (streamMonitor) {
                        int remaining = activeStreams.get(id) - 1;
                        if (remaining == 0) activeStreams.remove(id); else activeStreams.put(id, remaining);
                        streamMonitor.notifyAll();
                    }
                }
            }
        };
    }

    /** A delete holds the Media mutex while waiting, preventing new downloads from entering. */
    public boolean awaitStreamsClosed(long id, long timeoutMillis) {
        if (!heldByCurrentThread(id)) throw new IllegalStateException("Media mutex required before waiting for streams");
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMillis);
        synchronized (streamMonitor) {
            while (activeStreams.containsKey(id)) {
                long remaining = deadline - System.nanoTime();
                if (remaining <= 0) return false;
                try { TimeUnit.NANOSECONDS.timedWait(streamMonitor, remaining); }
                catch (InterruptedException e) { Thread.currentThread().interrupt(); return false; }
            }
            return true;
        }
    }

    public <T> T withLock(long mediaId, Supplier<T> action) {
        return withLocks(java.util.List.of(mediaId), action);
    }

    public boolean heldByCurrentThread(long mediaId) {
        Entry entry = entries.get(mediaId);
        return entry != null && entry.lock.isHeldByCurrentThread();
    }

    /** Acquire distinct Media IDs in ascending order and keep entries while held or awaited. */
    public <T> T withLocks(Collection<Long> mediaIds, Supplier<T> action) {
        var ids = mediaIds.stream().distinct().sorted().toList();
        if (org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive()
                && ids.stream().anyMatch(id -> !heldByCurrentThread(id)))
            throw new IllegalStateException("Cannot acquire additional Media mutexes inside a transaction");
        var held = new ArrayList<Held>(ids.size());
        try {
            for (long id : ids) {
                Entry entry = entries.compute(id, (key, previous) -> {
                    Entry value = previous == null ? new Entry() : previous;
                    value.references++;
                    return value;
                });
                entry.lock.lock();
                held.add(new Held(id, entry));
            }
            return action.get();
        }
        finally {
            for (int i = held.size() - 1; i >= 0; i--) {
                Held item = held.get(i);
                item.entry().lock.unlock();
                entries.compute(item.id(), (key, current) -> {
                    if (current != item.entry()) throw new IllegalStateException("Media mutex registry inconsistent");
                    return --current.references == 0 ? null : current;
                });
            }
        }
    }
}
