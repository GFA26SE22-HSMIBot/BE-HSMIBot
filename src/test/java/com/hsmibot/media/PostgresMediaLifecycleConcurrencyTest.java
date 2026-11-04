package com.hsmibot.media;

import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.beans.factory.annotation.Autowired;
import org.junit.jupiter.api.Test;
import com.hsmibot.media.service.MediaUploadFinalizer;
import com.hsmibot.media.service.MediaStorage;
import com.hsmibot.media.api.MediaUploadStatusRequest;
import org.springframework.transaction.support.TransactionTemplate;
import java.time.LocalDateTime;
import java.util.UUID;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicReference;
import org.springframework.jdbc.core.JdbcTemplate;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

/** Same real-service concurrency fixture against the explicitly isolated local PostgreSQL cluster. */
@EnabledIfEnvironmentVariable(named = "ISOLATED_SCHEMA_TEST_URL", matches = "jdbc:postgresql://127\\.0\\.0\\.1:[0-9]+/flyway_full_test")
class PostgresMediaLifecycleConcurrencyTest extends MediaRetentionIntegrationTest {
    @Autowired MediaUploadFinalizer finalizer;
    @Autowired JdbcTemplate jdbc;
    @DynamicPropertySource static void postgres(DynamicPropertyRegistry properties) {
        properties.add("spring.datasource.url", () -> System.getenv("ISOLATED_SCHEMA_TEST_URL"));
        properties.add("spring.datasource.username", () -> "lab");
        properties.add("spring.datasource.password", () -> {
            String password = System.getenv("ISOLATED_SCHEMA_TEST_PASSWORD");
            if (password == null || password.isBlank()) {
                throw new IllegalStateException("ISOLATED_SCHEMA_TEST_PASSWORD is missing in test JVM");
            }
            return password;
        });
        properties.add("spring.datasource.driver-class-name", () -> "org.postgresql.Driver");
        properties.add("spring.jpa.database-platform", () -> "org.hibernate.dialect.PostgreSQLDialect");
        properties.add("spring.jpa.hibernate.ddl-auto", () -> "validate");
        properties.add("spring.flyway.enabled", () -> true);
        properties.add("spring.flyway.url", () -> System.getenv("ISOLATED_SCHEMA_TEST_URL"));
        properties.add("spring.flyway.user", () -> "lab");
        properties.add("spring.flyway.password", () -> {
            String password = System.getenv("ISOLATED_SCHEMA_TEST_PASSWORD");
            if (password == null || password.isBlank()) {
                throw new IllegalStateException("ISOLATED_SCHEMA_TEST_PASSWORD is missing in test JVM");
            }
            return password;
        });
    }

    @Test void retentionRechecksOperationAfterWaitingForMediaMutex() throws Exception {
        long id = evidence(true).media(); UUID operation = UUID.randomUUID();
        var thread = new AtomicReference<Thread>(); var started = new CountDownLatch(1);
        var pool = Executors.newSingleThreadExecutor();
        try {
            var pending = operationLock.withLock(id, () -> {
                var result = pool.submit(() -> { thread.set(Thread.currentThread()); started.countDown(); return cleanup.run(days(8), false); });
                try {
                    assertThat(started.await(5, TimeUnit.SECONDS)).isTrue();
                    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
                    while (System.nanoTime() < deadline && !waitingForMutex(thread.get())) Thread.onSpinWait();
                    assertThat(waitingForMutex(thread.get())).isTrue();
                    jdbc.update("""
                        insert into media_storage_operation(operation_id,media_id,generation,attempt_token,operation_type,
                            object_key,staging_token,status,created_at,updated_at)
                        values (?,?,1,?,'UPLOAD',?,?,'RECEIVING',now(),now())
                        """, operation, id, UUID.randomUUID(), "media/test-" + operation, UUID.randomUUID());
                    return result;
                } catch (InterruptedException e) { Thread.currentThread().interrupt(); throw new IllegalStateException(e); }
            });
            assertThat(pending.get(10, TimeUnit.SECONDS).deleted()).isZero();
            assertThat(row(id).getUploadStatus()).isEqualTo("AVAILABLE");
            verify(storage, never()).delete(anyString());
        } finally { pool.shutdownNow(); jdbc.update("delete from media_storage_operation where operation_id=?", operation); }
    }

    private static boolean waitingForMutex(Thread thread) {
        if (thread == null || thread.getState() != Thread.State.WAITING) return false;
        for (StackTraceElement frame : thread.getStackTrace())
            if (frame.getClassName().equals(com.hsmibot.media.service.MediaOperationLock.class.getName()) && frame.getMethodName().equals("withLocks")) return true;
        return false;
    }

    @Test void uploadFinalizerWaitsForSameMutexBeforeInspectionAndDatabase() throws Exception {
        long id = capture();
        var expected = new MediaStorage.StoredObject(row(id).getObjectKey(), "image/jpeg", 1, "a".repeat(64));
        when(storage.inspect(expected.objectKey(), expected.contentType())).thenReturn(expected);
        var held = new CountDownLatch(1); var release = new CountDownLatch(1); var started = new CountDownLatch(1);
        var pool = Executors.newFixedThreadPool(2);
        try {
            var holder = pool.submit(() -> operationLock.withLock(id, () -> {
                held.countDown();
                try { if (!release.await(10, TimeUnit.SECONDS)) throw new IllegalStateException("test timeout"); }
                catch (InterruptedException e) { Thread.currentThread().interrupt(); throw new IllegalStateException(e); }
                return null;
            }));
            assertThat(held.await(10, TimeUnit.SECONDS)).isTrue();
            var finalizing = pool.submit(() -> { started.countDown(); return finalizer.finalizePublished(id, UUID.randomUUID(), 1, UUID.randomUUID(), expected, LocalDateTime.now()); });
            assertThat(started.await(5, TimeUnit.SECONDS)).isTrue();
            assertThatThrownBy(() -> finalizing.get(300, TimeUnit.MILLISECONDS)).isInstanceOf(TimeoutException.class);
            verify(storage, never()).inspect(anyString(), anyString());
            Boolean rowLockAvailable = new TransactionTemplate(manager).execute(tx -> media.lockById(id).isPresent());
            assertThat(rowLockAvailable).isTrue();
            release.countDown(); holder.get(10, TimeUnit.SECONDS);
            assertThat(finalizing.get(10, TimeUnit.SECONDS)).isFalse();
            verify(storage).inspect(expected.objectKey(), expected.contentType());
        } finally { release.countDown(); pool.shutdownNow(); }
    }

    @Test void deleteWaitsWhileUploadPublishesAndFinalizesUnderSameMutex() throws Exception {
        long id = capture(); String key = row(id).getObjectKey();
        UUID operation = UUID.randomUUID(), attempt = UUID.randomUUID(), staging = UUID.randomUUID();
        String account = "mutex-" + UUID.randomUUID(); String hash = "a".repeat(64);
        var staged = new MediaStorage.StagedObject(staging.toString(), 2, hash);
        var expected = new MediaStorage.StoredObject(key, "image/jpeg", 2, hash);
        var publishing = new CountDownLatch(1); var release = new CountDownLatch(1); var started = new CountDownLatch(1);
        var pool = Executors.newFixedThreadPool(2);
        try {
            jdbc.update("update media set upload_status='PENDING', storage_provider=null, storage_sha256=null, storage_size_bytes=null where media_id=?", id);
            jdbc.update("insert into media_quota_account values (?,100,0,2,now())", account);
            jdbc.update("""
                insert into media_storage_operation(operation_id,media_id,generation,attempt_token,operation_type,object_key,staging_token,status,expected_size,expected_sha256,content_type,created_at,updated_at)
                values (?,?,1,?,'UPLOAD',?,?,'PREPARED',2,?,'image/jpeg',now(),now())
                """, operation, id, attempt, key, staging, hash);
            jdbc.update("insert into media_quota_reservation values (?,?,0,2,'HELD',now(),now())", operation, account);
            when(storage.publish(key, "image/jpeg", staged)).thenAnswer(call -> {
                publishing.countDown(); if (!release.await(10, TimeUnit.SECONDS)) throw new java.io.IOException("test timeout"); return expected;
            });
            when(storage.inspect(key, "image/jpeg")).thenReturn(expected);
            var upload = pool.submit(() -> finalizer.publishAndFinalize(id, operation, 1, attempt, key, "image/jpeg", staged, LocalDateTime.now()));
            assertThat(publishing.await(10, TimeUnit.SECONDS)).isTrue();
            var deletion = pool.submit(() -> { started.countDown(); mediaService.delete(owner, id); });
            assertThat(started.await(5, TimeUnit.SECONDS)).isTrue();
            assertThatThrownBy(() -> deletion.get(300, TimeUnit.MILLISECONDS)).isInstanceOf(TimeoutException.class);
            Boolean rowLockAvailable = new TransactionTemplate(manager).execute(tx -> media.lockById(id).isPresent());
            assertThat(rowLockAvailable).isTrue();
            release.countDown(); assertThat(upload.get(10, TimeUnit.SECONDS)).isTrue(); deletion.get(10, TimeUnit.SECONDS);
            assertThat(row(id).getUploadStatus()).isEqualTo("DELETED");
            verify(storage).publish(key, "image/jpeg", staged);
            verify(storage).delete(key);
        } finally {
            release.countDown(); pool.shutdownNow();
            jdbc.update("delete from media_quota_reservation where operation_id=?", operation);
            jdbc.update("delete from media_storage_operation where operation_id=?", operation);
            jdbc.update("delete from media_quota_account where account_id=?", account);
        }
    }

    @Test void retentionWaitsWhileUploadFinalizerInspectsUnderSameMutex() throws Exception {
        long id = evidence(true).media(); String key = row(id).getObjectKey();
        var expected = new MediaStorage.StoredObject(key, "image/jpeg", 1, "a".repeat(64));
        var inspecting = new CountDownLatch(1); var release = new CountDownLatch(1); var started = new CountDownLatch(1);
        var pool = Executors.newFixedThreadPool(2);
        try {
            when(storage.inspect(key, "image/jpeg")).thenAnswer(call -> {
                inspecting.countDown(); if (!release.await(10, TimeUnit.SECONDS)) throw new java.io.IOException("test timeout"); return expected;
            });
            var finalizing = pool.submit(() -> finalizer.finalizePublished(id, UUID.randomUUID(), 1, UUID.randomUUID(), expected, LocalDateTime.now()));
            assertThat(inspecting.await(10, TimeUnit.SECONDS)).isTrue();
            var retained = pool.submit(() -> { started.countDown(); return cleanup.run(days(8), false); });
            assertThat(started.await(5, TimeUnit.SECONDS)).isTrue();
            assertThatThrownBy(() -> retained.get(300, TimeUnit.MILLISECONDS)).isInstanceOf(TimeoutException.class);
            Boolean rowLockAvailable = new TransactionTemplate(manager).execute(tx -> media.lockById(id).isPresent());
            assertThat(rowLockAvailable).isTrue();
            release.countDown(); assertThat(finalizing.get(10, TimeUnit.SECONDS)).isFalse();
            assertThat(retained.get(10, TimeUnit.SECONDS).deleted()).isEqualTo(1);
            assertThat(row(id).getUploadStatus()).isEqualTo("DELETED");
        } finally { release.countDown(); pool.shutdownNow(); }
    }

    @Test void uploadStatusWaitsForFinalizerAndCannotDowngradeAvailable() throws Exception {
        long id = capture(); String key = row(id).getObjectKey();
        var expected = new MediaStorage.StoredObject(key, "image/jpeg", 1, "a".repeat(64));
        var inspecting = new CountDownLatch(1); var release = new CountDownLatch(1); var started = new CountDownLatch(1);
        var pool = Executors.newFixedThreadPool(2);
        try {
            when(storage.inspect(key, "image/jpeg")).thenAnswer(call -> {
                inspecting.countDown(); if (!release.await(10, TimeUnit.SECONDS)) throw new java.io.IOException("test timeout"); return expected;
            });
            var finalizing = pool.submit(() -> finalizer.finalizePublished(id, UUID.randomUUID(), 1, UUID.randomUUID(), expected, LocalDateTime.now()));
            assertThat(inspecting.await(10, TimeUnit.SECONDS)).isTrue();
            var status = pool.submit(() -> { started.countDown(); return mediaService.uploadStatus(owner,id,new MediaUploadStatusRequest("PENDING",null)); });
            assertThat(started.await(5, TimeUnit.SECONDS)).isTrue();
            assertThatThrownBy(() -> status.get(300, TimeUnit.MILLISECONDS)).isInstanceOf(TimeoutException.class);
            release.countDown(); assertThat(finalizing.get(10, TimeUnit.SECONDS)).isFalse();
            assertThatThrownBy(() -> status.get(10, TimeUnit.SECONDS)).hasCauseInstanceOf(IllegalArgumentException.class);
            assertThat(row(id).getUploadStatus()).isEqualTo("AVAILABLE");
        } finally { release.countDown(); pool.shutdownNow(); }
    }
}
