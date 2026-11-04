package com.hsmibot.media.service;

import org.springframework.stereotype.Component;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Supplier;
import java.util.Collection;
import java.util.ArrayList;
import java.util.concurrent.ConcurrentHashMap;

/** Per-Media mutex for a single Backend process; the exclusive media-root lock is also required. */
@Component
public final class MediaOperationLock {
    private static final class Entry {
        final ReentrantLock lock = new ReentrantLock(true);
        int references;
    }
    private record Held(long id, Entry entry) {}
    private final ConcurrentHashMap<Long, Entry> entries = new ConcurrentHashMap<>();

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
