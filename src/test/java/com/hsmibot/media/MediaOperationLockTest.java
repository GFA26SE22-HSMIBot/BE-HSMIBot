package com.hsmibot.media;

import com.hsmibot.media.service.MediaOperationLock;
import org.junit.jupiter.api.Test;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import static org.assertj.core.api.Assertions.assertThat;

class MediaOperationLockTest {
    @Test void reversedIdsDoNotDeadlock() throws Exception {
        var locks = new MediaOperationLock(); var start = new CountDownLatch(1);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var one = pool.submit(() -> { start.await(); return locks.withLocks(List.of(1L, 2L, 257L), () -> 1); });
            var two = pool.submit(() -> { start.await(); return locks.withLocks(List.of(257L, 2L, 1L), () -> 2); });
            start.countDown();
            assertThat(one.get(5, TimeUnit.SECONDS)).isEqualTo(1);
            assertThat(two.get(5, TimeUnit.SECONDS)).isEqualTo(2);
        }
    }

    @Test void exceptionReleasesAllLocks() throws Exception {
        var locks = new MediaOperationLock();
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> locks.withLocks(List.of(2L, 1L), () -> { throw new IllegalStateException("failure"); }))
                .isInstanceOf(IllegalStateException.class);
        try (var pool = Executors.newSingleThreadExecutor()) {
            assertThat(pool.submit(() -> locks.withLocks(List.of(1L, 2L), () -> 3)).get(5, TimeUnit.SECONDS)).isEqualTo(3);
        }
    }

    @Test void ownershipIsSpecificToMediaId() {
        var locks = new MediaOperationLock();
        locks.withLock(1, () -> {
            assertThat(locks.heldByCurrentThread(1)).isTrue();
            assertThat(locks.heldByCurrentThread(257)).isFalse();
            return null;
        });
        assertThat(locks.heldByCurrentThread(1)).isFalse();
    }

    @Test void transactionCannotAcquireAnAdditionalMediaMutex() {
        var locks = new MediaOperationLock();
        locks.withLock(1, () -> {
            org.springframework.transaction.support.TransactionSynchronizationManager.setActualTransactionActive(true);
            try {
                assertThat(locks.withLock(1, () -> 1)).isEqualTo(1);
                org.assertj.core.api.Assertions.assertThatThrownBy(() -> locks.withLock(2, () -> 2))
                        .isInstanceOf(IllegalStateException.class).hasMessageContaining("additional Media mutexes");
            } finally {
                org.springframework.transaction.support.TransactionSynchronizationManager.setActualTransactionActive(false);
            }
            return null;
        });
        assertThat(locks.heldByCurrentThread(1)).isFalse();
    }
}
