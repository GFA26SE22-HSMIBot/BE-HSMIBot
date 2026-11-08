package com.hsmibot.migration;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.dao.DataAccessException;
import javax.sql.DataSource;
import java.sql.SQLException;
import com.hsmibot.media.repository.MediaStorageOperationTransitions;
import com.hsmibot.media.service.MediaStorage;
import com.hsmibot.media.service.MediaOperationLock;
import java.time.LocalDateTime;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Validates the already-migrated, explicitly supplied disposable PostgreSQL database. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
@ActiveProfiles("test")
@EnabledIfEnvironmentVariable(named = "ISOLATED_SCHEMA_TEST_URL", matches = "jdbc:postgresql://127\\.0\\.0\\.1:[0-9]+/flyway_full_test")
class IsolatedPostgresSchemaValidationTest {
    @DynamicPropertySource static void database(DynamicPropertyRegistry properties) {
        properties.add("spring.datasource.url", () -> System.getenv("ISOLATED_SCHEMA_TEST_URL"));
        properties.add("spring.datasource.username", () -> "lab");
        properties.add("spring.datasource.password", () -> {
            String password=System.getenv("ISOLATED_SCHEMA_TEST_PASSWORD");
            if(password==null || password.isBlank())throw new IllegalStateException("ISOLATED_SCHEMA_TEST_PASSWORD is missing in test JVM");
            return password;
        });
        properties.add("spring.datasource.driver-class-name", () -> "org.postgresql.Driver");
        properties.add("spring.jpa.database-platform", () -> "org.hibernate.dialect.PostgreSQLDialect");
        properties.add("spring.jpa.hibernate.ddl-auto", () -> "validate");
        properties.add("spring.flyway.enabled", () -> false);
    }

    @Autowired JdbcTemplate jdbc;
    @Autowired MediaStorageOperationTransitions transitions;
    @Autowired PlatformTransactionManager transactionManager;
    @Autowired DataSource dataSource;
    @Autowired MediaOperationLock operationLock;

    private boolean finalizeLocked(long mediaId, UUID op, long generation, UUID token, MediaStorage.StoredObject canonical, LocalDateTime now) {
        return operationLock.withLock(mediaId, () -> transitions.finalizeUpload(mediaId, op, generation, token, canonical, now));
    }

    private void lockedRollback(Runnable action) {
        operationLock.withLock(1, () -> {
            new TransactionTemplate(transactionManager).executeWithoutResult(tx -> {
                action.run();
                tx.setRollbackOnly();
            });
            return null;
        });
    }

    @Test void validatesAllEntitiesAgainstMigratedSchema() {
        assertThat(jdbc.queryForObject("select current_database()", String.class)).isEqualTo("flyway_full_test");
        assertThat(jdbc.queryForObject("select count(*) from flyway_schema_history where version = '58' and success", Integer.class)).isEqualTo(1);
    }

    @Test void finalizeRejectsMutexReleasedBeforeTransactionCommit() {
        var canonical = new MediaStorage.StoredObject("media/1", "image/png", 2, "a".repeat(64));
        var status = new java.util.concurrent.atomic.AtomicReference<org.springframework.transaction.TransactionStatus>();
        operationLock.withLock(1, () -> {
            status.set(transactionManager.getTransaction(new org.springframework.transaction.support.DefaultTransactionDefinition()));
            transitions.finalizeUpload(1, UUID.randomUUID(), 1, UUID.randomUUID(), canonical, LocalDateTime.now());
            return null;
        });
        assertThatThrownBy(() -> transactionManager.commit(status.get()))
                .hasMessageContaining("mutex released before finalize commit");
    }

    @Test @Transactional void prepareRequiresCurrentTokenAndGeneration() {
        UUID op = UUID.randomUUID(), token = UUID.randomUUID();
        insertReceiving(op, token);
        var now = LocalDateTime.now();
        assertThat(transitions.prepareUpload(1, op, 1, UUID.randomUUID(), 2, "a".repeat(64), "image/png", now)).isFalse();
        assertThat(transitions.prepareUpload(1, op, 2, token, 2, "a".repeat(64), "image/png", now)).isFalse();
        assertThat(transitions.prepareUpload(1, op, 1, token, 2, "a".repeat(64), "image/png", now)).isTrue();
        assertThat(transitions.prepareUpload(1, op, 1, token, 2, "a".repeat(64), "image/png", now)).isFalse();
        assertThat(jdbc.queryForObject("select status from media_storage_operation where operation_id=?", String.class, op)).isEqualTo("PREPARED");
    }

    @Test void uploadFinalizeTransfersOnlyStagingChargeAndIsIdempotent() { lockedRollback(() -> {
        UUID op = UUID.randomUUID(), token = UUID.randomUUID();
        insertReceiving(op, token);
        jdbc.update("insert into media_quota_account values ('test',100,0,0,now())");
        var now = LocalDateTime.of(2026, 1, 2, 3, 4);
        assertThat(transitions.reserveUpload(1, op, 1, token, "test", 4, 6, now)).isTrue();
        assertThat(transitions.prepareUpload(1, op, 1, token, 2, "a".repeat(64), "image/png", now)).isTrue();
        var canonical = new MediaStorage.StoredObject("media/1", "image/png", 2, "a".repeat(64));
        assertThat(finalizeLocked(1, op, 1, UUID.randomUUID(), canonical, now)).isFalse();
        assertThat(finalizeLocked(1, op, 1, token, new MediaStorage.StoredObject("media/1", "image/png", 2, "b".repeat(64)), now)).isFalse();
        assertThat(finalizeLocked(1, op, 1, token, canonical, now)).isTrue();
        assertThat(finalizeLocked(1, op, 1, token, canonical, now)).isTrue();
        var quota = jdbc.queryForMap("select published_bytes,reserved_bytes from media_quota_account where account_id='test'");
        assertThat(((Number) quota.get("published_bytes")).longValue()).isEqualTo(2);
        assertThat(((Number) quota.get("reserved_bytes")).longValue()).isEqualTo(4);
        var reservation = jdbc.queryForMap("select spool_bytes,staging_bytes,status from media_quota_reservation where operation_id=?", op);
        assertThat(((Number) reservation.get("spool_bytes")).longValue()).isEqualTo(4);
        assertThat(((Number) reservation.get("staging_bytes")).longValue()).isZero();
        assertThat(reservation.get("status")).isEqualTo("HELD");
        assertThat(jdbc.queryForObject("select upload_status from media where media_id=1", String.class)).isEqualTo("AVAILABLE");
        assertThat(jdbc.queryForObject("select accounting_status from media_storage_operation where operation_id=?", String.class, op)).isEqualTo("APPLIED");
    }); }

    @Test void publicationPreflightRejectsStaleAttemptAndWrongStaging() { lockedRollback(() -> {
        UUID op = UUID.randomUUID(), token = UUID.randomUUID(); insertReceiving(op, token);
        jdbc.update("insert into media_quota_account values ('test',100,0,0,now())");
        var now = LocalDateTime.now();
        assertThat(transitions.reserveUpload(1, op, 1, token, "test", 0, 2, now)).isTrue();
        assertThat(transitions.prepareUpload(1, op, 1, token, 2, "a".repeat(64), "image/png", now)).isTrue();
        UUID staging = jdbc.queryForObject("select staging_token from media_storage_operation where operation_id=?", UUID.class, op);
        var staged = new MediaStorage.StagedObject(staging.toString(), 2, "a".repeat(64));
        operationLock.withLock(1, () -> {
            assertThat(transitions.uploadPublishable(1, op, 1, UUID.randomUUID(), "media/1", "image/png", staged)).isFalse();
            assertThat(transitions.uploadPublishable(1, op, 1, token, "media/1", "image/png", new MediaStorage.StagedObject(UUID.randomUUID().toString(), 2, "a".repeat(64)))).isFalse();
            assertThat(transitions.uploadPublishable(1, op, 1, token, "media/1", "image/png", staged)).isTrue();
            return null;
        });
    }); }

    @Test void uploadFinalizeRejectsInsufficientStagingReservation() { lockedRollback(() -> {
        UUID op = UUID.randomUUID(), token = UUID.randomUUID();
        insertReceiving(op, token);
        jdbc.update("insert into media_quota_account values ('test',100,0,0,now())");
        var now = LocalDateTime.now();
        assertThat(transitions.reserveUpload(1, op, 1, token, "test", 4, 1, now)).isTrue();
        assertThat(transitions.prepareUpload(1, op, 1, token, 2, "a".repeat(64), "image/png", now)).isTrue();
        assertThat(finalizeLocked(1, op, 1, token, new MediaStorage.StoredObject("media/1", "image/png", 2, "a".repeat(64)), now)).isFalse();
        assertThat(jdbc.queryForObject("select status from media_storage_operation where operation_id=?", String.class, op)).isEqualTo("PREPARED");
        assertThat(jdbc.queryForObject("select published_bytes from media_quota_account where account_id='test'", Long.class)).isZero();
    }); }

    @Test void uploadFinalizeDoesNotReviveDeletedMedia() { lockedRollback(() -> {
        UUID op = UUID.randomUUID(), token = UUID.randomUUID();
        insertReceiving(op, token);
        jdbc.update("insert into media_quota_account values ('test',100,0,0,now())");
        var now = LocalDateTime.now();
        assertThat(transitions.reserveUpload(1, op, 1, token, "test", 0, 2, now)).isTrue();
        assertThat(transitions.prepareUpload(1, op, 1, token, 2, "a".repeat(64), "image/png", now)).isTrue();
        jdbc.update("update media set upload_status='DELETED' where media_id=1");
        assertThat(finalizeLocked(1, op, 1, token, new MediaStorage.StoredObject("media/1", "image/png", 2, "a".repeat(64)), now)).isFalse();
        assertThat(jdbc.queryForObject("select reserved_bytes from media_quota_account where account_id='test'", Long.class)).isEqualTo(2L);
        assertThat(jdbc.queryForObject("select status from media_storage_operation where operation_id=?", String.class, op)).isEqualTo("PREPARED");
    }); }

    @Test void uploadFinalizeRollbackLeavesMetadataIntentAndQuotaUnchanged() {
        String account = "test-" + UUID.randomUUID();
        UUID op = UUID.randomUUID(), token = UUID.randomUUID();
        Long mediaId = jdbc.queryForObject("""
                insert into media(media_type,upload_status,media_source,retention_class)
                values ('IMAGE','PENDING','ROBOT_EVENT','UNKNOWN') returning media_id
                """, Long.class);
        var now = LocalDateTime.of(2026, 1, 2, 3, 4);
        var canonical = new MediaStorage.StoredObject("media/1", "image/png", 2, "a".repeat(64));
        try {
            jdbc.update("insert into media_quota_account values (?,100,0,0,now())", account);
            insertReceivingForMedia(op, token, mediaId);
            new TransactionTemplate(transactionManager).executeWithoutResult(s -> {
                assertThat(transitions.reserveUpload(mediaId, op, 1, token, account, 4, 6, now)).isTrue();
                assertThat(transitions.prepareUpload(mediaId, op, 1, token, 2, "a".repeat(64), "image/png", now)).isTrue();
            });
            operationLock.withLock(mediaId, () -> { new TransactionTemplate(transactionManager).executeWithoutResult(s -> {
                assertThat(transitions.finalizeUpload(mediaId, op, 1, token, canonical, now)).isTrue();
                s.setRollbackOnly();
            }); return null; });
            assertThat(jdbc.queryForObject("select upload_status from media where media_id=?", String.class, mediaId)).isEqualTo("PENDING");
            assertThat(jdbc.queryForObject("select status from media_storage_operation where operation_id=?", String.class, op)).isEqualTo("PREPARED");
            var unchanged = jdbc.queryForMap("select published_bytes,reserved_bytes from media_quota_account where account_id=?", account);
            assertThat(((Number) unchanged.get("published_bytes")).longValue()).isZero();
            assertThat(((Number) unchanged.get("reserved_bytes")).longValue()).isEqualTo(10);
            operationLock.withLock(mediaId, () -> { new TransactionTemplate(transactionManager).executeWithoutResult(s ->
                    assertThat(transitions.finalizeUpload(mediaId, op, 1, token, canonical, now)).isTrue()); return null; });
            assertThat(jdbc.queryForObject("select expires_at from media where media_id=?", LocalDateTime.class, mediaId)).isEqualTo(now.plusDays(14));
        } finally {
            jdbc.update("delete from media_quota_reservation where operation_id=?", op);
            jdbc.update("delete from media_storage_operation where operation_id=?", op);
            jdbc.update("delete from media_quota_account where account_id=?", account);
            jdbc.update("delete from media where media_id=?", mediaId);
        }
    }

    @Test void concurrentUploadFinalizeAppliesAccountingOnce() throws Exception {
        String account = "test-" + UUID.randomUUID();
        UUID op = UUID.randomUUID(), token = UUID.randomUUID();
        Long mediaId = jdbc.queryForObject("insert into media(media_type,upload_status) values ('IMAGE','PENDING') returning media_id", Long.class);
        var now = LocalDateTime.of(2026, 1, 2, 3, 4);
        var canonical = new MediaStorage.StoredObject("media/1", "image/png", 2, "a".repeat(64));
        try (var pool = Executors.newFixedThreadPool(2)) {
            jdbc.update("insert into media_quota_account values (?,100,0,0,now())", account);
            insertReceivingForMedia(op, token, mediaId);
            new TransactionTemplate(transactionManager).executeWithoutResult(s -> {
                assertThat(transitions.reserveUpload(mediaId, op, 1, token, account, 4, 6, now)).isTrue();
                assertThat(transitions.prepareUpload(mediaId, op, 1, token, 2, "a".repeat(64), "image/png", now)).isTrue();
            });
            var start = new CountDownLatch(1);
            var one = pool.submit(() -> { start.await(); return operationLock.withLock(mediaId, () -> new TransactionTemplate(transactionManager).execute(s -> transitions.finalizeUpload(mediaId, op, 1, token, canonical, now))); });
            var two = pool.submit(() -> { start.await(); return operationLock.withLock(mediaId, () -> new TransactionTemplate(transactionManager).execute(s -> transitions.finalizeUpload(mediaId, op, 1, token, canonical, now))); });
            start.countDown();
            assertThat(one.get(10, TimeUnit.SECONDS)).isTrue();
            assertThat(two.get(10, TimeUnit.SECONDS)).isTrue();
            var quota = jdbc.queryForMap("select published_bytes,reserved_bytes from media_quota_account where account_id=?", account);
            assertThat(((Number) quota.get("published_bytes")).longValue()).isEqualTo(2);
            assertThat(((Number) quota.get("reserved_bytes")).longValue()).isEqualTo(4);
        } finally {
            jdbc.update("delete from media_quota_reservation where operation_id=?", op);
            jdbc.update("delete from media_storage_operation where operation_id=?", op);
            jdbc.update("delete from media_quota_account where account_id=?", account);
            jdbc.update("delete from media where media_id=?", mediaId);
        }
    }

    @Test void finalizeHoldsMediaRowLockAgainstAnotherWriterUntilCommit() throws Exception {
        String account = "test-" + UUID.randomUUID();
        UUID op = UUID.randomUUID(), token = UUID.randomUUID();
        Long mediaId = jdbc.queryForObject("insert into media(media_type,upload_status) values ('IMAGE','PENDING') returning media_id", Long.class);
        var now = LocalDateTime.of(2026, 1, 2, 3, 4);
        var canonical = new MediaStorage.StoredObject("media/1", "image/png", 2, "a".repeat(64));
        var locked = new CountDownLatch(1); var release = new CountDownLatch(1);
        try (var pool = Executors.newSingleThreadExecutor()) {
            jdbc.update("insert into media_quota_account values (?,100,0,0,now())", account);
            insertReceivingForMedia(op, token, mediaId);
            new TransactionTemplate(transactionManager).executeWithoutResult(s -> {
                assertThat(transitions.reserveUpload(mediaId, op, 1, token, account, 4, 6, now)).isTrue();
                assertThat(transitions.prepareUpload(mediaId, op, 1, token, 2, "a".repeat(64), "image/png", now)).isTrue();
            });
            var finishing = pool.submit(() -> operationLock.withLock(mediaId, () -> new TransactionTemplate(transactionManager).execute(s -> {
                boolean result = transitions.finalizeUpload(mediaId, op, 1, token, canonical, now);
                locked.countDown();
                try { if (!release.await(10, TimeUnit.SECONDS)) throw new IllegalStateException("test timeout"); }
                catch (InterruptedException e) { Thread.currentThread().interrupt(); throw new IllegalStateException(e); }
                return result;
            })));
            assertThat(locked.await(10, TimeUnit.SECONDS)).isTrue();
            try (var connection = dataSource.getConnection()) {
                connection.setAutoCommit(false);
                try (var statement = connection.prepareStatement("select media_id from media where media_id=? for update nowait")) {
                    statement.setLong(1, mediaId);
                    assertThatThrownBy(statement::executeQuery).isInstanceOf(SQLException.class)
                            .extracting(e -> ((SQLException) e).getSQLState()).isEqualTo("55P03");
                } finally { connection.rollback(); }
            } finally { release.countDown(); }
            assertThat(finishing.get(10, TimeUnit.SECONDS)).isTrue();
            assertThat(jdbc.queryForObject("select upload_status from media where media_id=?", String.class, mediaId)).isEqualTo("AVAILABLE");
        } finally {
            release.countDown();
            jdbc.update("delete from media_quota_reservation where operation_id=?", op);
            jdbc.update("delete from media_storage_operation where operation_id=?", op);
            jdbc.update("delete from media_quota_account where account_id=?", account);
            jdbc.update("delete from media where media_id=?", mediaId);
        }
    }

    @Test @Transactional void databaseRejectsTwoUnresolvedOperationsForOneMedia() {
        insertReceiving(UUID.randomUUID(), UUID.randomUUID());
        assertThatThrownBy(() -> jdbc.update("""
                insert into media_storage_operation(operation_id,media_id,generation,attempt_token,operation_type,object_key,staging_token,status,created_at,updated_at)
                values (?,1,2,?,'UPLOAD','media/1',?,'RECEIVING',now(),now())
                """, UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID())).isInstanceOf(DataAccessException.class);
    }

    @Test @Transactional void databaseRejectsQuotaOverLimit() {
        assertThatThrownBy(() -> jdbc.update("insert into media_quota_account values ('test',10,8,3,now())"))
                .isInstanceOf(DataAccessException.class);
    }

    @Test @Transactional void reservationHonorsQuotaAndAttemptToken() {
        UUID op = UUID.randomUUID(), token = UUID.randomUUID();
        insertReceiving(op, token);
        jdbc.update("insert into media_quota_account values ('test',10,2,0,now())");
        var now = LocalDateTime.now();
        assertThat(transitions.reserveUpload(1, op, 1, UUID.randomUUID(), "test", 4, 4, now)).isFalse();
        assertThat(transitions.reserveUpload(1, op, 1, token, "test", 5, 4, now)).isFalse();
        assertThat(transitions.reserveUpload(1, op, 1, token, "test", 4, 4, now)).isTrue();
        assertThat(transitions.reserveUpload(1, op, 1, token, "test", 4, 4, now)).isTrue();
        assertThat(transitions.reserveUpload(1, op, 1, UUID.randomUUID(), "test", 4, 4, now)).isFalse();
        assertThat(jdbc.queryForObject("select reserved_bytes from media_quota_account where account_id='test'", Long.class)).isEqualTo(8L);
        assertThat(jdbc.queryForObject("select status from media_quota_reservation where operation_id=?", String.class, op)).isEqualTo("HELD");
    }

    @Test void concurrentReservationsCannotExceedSharedQuota() throws Exception {
        String account = "test-" + UUID.randomUUID();
        UUID op1 = UUID.randomUUID(), op2 = UUID.randomUUID(), token1 = UUID.randomUUID(), token2 = UUID.randomUUID();
        Long media1 = jdbc.queryForObject("insert into media(media_type,upload_status) values ('IMAGE','PENDING') returning media_id", Long.class);
        Long media2 = jdbc.queryForObject("insert into media(media_type,upload_status) values ('IMAGE','PENDING') returning media_id", Long.class);
        jdbc.update("insert into media_quota_account values (?,10,0,0,now())", account);
        try (var pool = Executors.newFixedThreadPool(2)) {
            insertReceivingForMedia(op1, token1, media1);
            insertReceivingForMedia(op2, token2, media2);
            var start = new CountDownLatch(1);
            var one = pool.submit(() -> { start.await(); return new TransactionTemplate(transactionManager).execute(s -> transitions.reserveUpload(media1, op1, 1, token1, account, 4, 4, LocalDateTime.now())); });
            var two = pool.submit(() -> { start.await(); return new TransactionTemplate(transactionManager).execute(s -> transitions.reserveUpload(media2, op2, 1, token2, account, 4, 4, LocalDateTime.now())); });
            start.countDown();
            assertThat((one.get(10, TimeUnit.SECONDS) ? 1 : 0) + (two.get(10, TimeUnit.SECONDS) ? 1 : 0)).isEqualTo(1);
            assertThat(jdbc.queryForObject("select reserved_bytes from media_quota_account where account_id=?", Long.class, account)).isEqualTo(8L);
            assertThat(jdbc.queryForObject("select count(*) from media_quota_reservation where account_id=?", Integer.class, account)).isEqualTo(1);
        } finally {
            jdbc.update("delete from media_quota_reservation where account_id=?", account);
            jdbc.update("delete from media_storage_operation where operation_id in (?,?)", op1, op2);
            jdbc.update("delete from media_quota_account where account_id=?", account);
            jdbc.update("delete from media where media_id in (?,?)", media1, media2);
        }
    }

    @Test @Transactional void databaseRejectsDeleteConfirmationWithoutReceipt() {
        assertThatThrownBy(() -> jdbc.update("""
                insert into media_storage_operation(operation_id,media_id,generation,attempt_token,operation_type,object_key,status,
                    expected_size,expected_sha256,device_id,inode,mount_identity,created_at,updated_at)
                values (?,1,1,?,'DELETE','media/1','DELETE_EFFECT_CONFIRMED',1,?,1,2,'mount',now(),now())
                """, UUID.randomUUID(), UUID.randomUUID(), "a".repeat(64))).isInstanceOf(DataAccessException.class);
    }

    @Test @Transactional void deleteConfirmationRequiresCurrentAttemptAndReceipt() {
        UUID operation = UUID.randomUUID(), token = UUID.randomUUID();
        jdbc.update("""
                insert into media_storage_operation(operation_id,media_id,generation,attempt_token,operation_type,object_key,status,
                    expected_size,expected_sha256,device_id,inode,mount_identity,created_at,updated_at)
                values (?,1,1,?,'DELETE','media/1','DELETE_PREPARED',1,?,1,2,'mount',now(),now())
                """, operation, token, "a".repeat(64));
        var now = LocalDateTime.now();
        assertThat(transitions.confirmDeleteEffect(1, operation, 1, UUID.randomUUID(), 1, 2, "b".repeat(64), now)).isFalse();
        assertThat(transitions.confirmDeleteEffect(1, operation, 1, token, 1, 2, "b".repeat(64), now)).isTrue();
        assertThat(transitions.confirmDeleteEffect(1, operation, 1, token, 1, 2, "b".repeat(64), now)).isFalse();
        assertThat(jdbc.queryForObject("select accounting_status from media_storage_operation where operation_id=?", String.class, operation)).isEqualTo("PENDING");
    }

    private void insertReceiving(UUID operation, UUID token) {
        insertReceivingForMedia(operation, token, 1L);
    }

    private void insertReceivingForMedia(UUID operation, UUID token, long mediaId) {
        jdbc.update("""
                insert into media_storage_operation(operation_id,media_id,generation,attempt_token,operation_type,object_key,staging_token,status,created_at,updated_at)
                values (?,?,1,?,'UPLOAD','media/1',?,'RECEIVING',now(),now())
                """, operation, mediaId, token, UUID.randomUUID());
    }
}
