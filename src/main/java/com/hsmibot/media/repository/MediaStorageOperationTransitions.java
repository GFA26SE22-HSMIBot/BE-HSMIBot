package com.hsmibot.media.repository;

import com.hsmibot.media.entity.Media;
import com.hsmibot.media.service.MediaRetentionPolicy;
import com.hsmibot.media.service.MediaStorage;
import com.hsmibot.media.service.MediaOperationLock;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.LocalDateTime;
import java.util.Objects;
import java.util.UUID;

/** Conditional DB transitions only; callers must first verify filesystem evidence and own the per-Media mutex. */
@Repository
public class MediaStorageOperationTransitions {
    private final JdbcTemplate jdbc;
    private final MediaOperationLock operationLock;

    public MediaStorageOperationTransitions(JdbcTemplate jdbc, MediaOperationLock operationLock) { this.jdbc = jdbc; this.operationLock = operationLock; }

    /** The caller owns the transaction and must commit before publication. Returns false on stale state/token. */
    @Transactional(propagation = Propagation.MANDATORY)
    public boolean prepareUpload(long mediaId, UUID operationId, long generation, UUID token,
                                 long size, String sha256, String mime, LocalDateTime now) {
        if (!lock(mediaId, operationId)) return false;
        return jdbc.update("""
                UPDATE media_storage_operation SET status='PREPARED', expected_size=?, expected_sha256=?,
                    content_type=?, updated_at=?
                WHERE operation_id=? AND media_id=? AND generation=? AND attempt_token=?
                  AND operation_type='UPLOAD' AND status='RECEIVING' AND accounting_status='PENDING'
                  AND EXISTS (SELECT 1 FROM media m WHERE m.media_id=? AND COALESCE(m.upload_status, 'PENDING') <> 'DELETED')
                """, size, sha256, mime, now, operationId, mediaId, generation, token, mediaId) == 1;
    }

    /** Call only after verifying the durable matching receipt. Does not apply deletion accounting. */
    @Transactional(propagation = Propagation.MANDATORY)
    public boolean confirmDeleteEffect(long mediaId, UUID operationId, long generation, UUID token,
                                       long journalGeneration, long journalSequence, String receiptSha256,
                                       LocalDateTime now) {
        if (!lock(mediaId, operationId)) return false;
        return jdbc.update("""
                UPDATE media_storage_operation SET status='DELETE_EFFECT_CONFIRMED', journal_generation=?,
                    journal_sequence=?, receipt_sha256=?, updated_at=?
                WHERE operation_id=? AND media_id=? AND generation=? AND attempt_token=?
                  AND operation_type='DELETE' AND status='DELETE_PREPARED' AND accounting_status='PENDING'
                  AND EXISTS (SELECT 1 FROM media m WHERE m.media_id=? AND COALESCE(m.upload_status, 'PENDING') <> 'DELETED')
                """, journalGeneration, journalSequence, receiptSha256, now, operationId, mediaId, generation, token, mediaId) == 1;
    }

    /** Reserve in the caller's transaction after Media/operation locks; exact retries are idempotent. */
    @Transactional(propagation = Propagation.MANDATORY)
    public boolean reserveUpload(long mediaId, UUID operationId, long generation, UUID token, String account,
                                 long spoolBytes, long stagingBytes, LocalDateTime now) {
        if (spoolBytes < 0 || stagingBytes < 0) throw new IllegalArgumentException("Negative reservation");
        long total = Math.addExact(spoolBytes, stagingBytes);
        if (!lock(mediaId, operationId)) return false;
        Integer active = jdbc.queryForObject("""
                SELECT count(*) FROM media_storage_operation WHERE operation_id=? AND media_id=? AND generation=?
                    AND attempt_token=? AND operation_type='UPLOAD' AND status='RECEIVING' AND accounting_status='PENDING'
                """, Integer.class, operationId, mediaId, generation, token);
        if (active == null || active != 1) return false;
        var prior = jdbc.queryForList("SELECT account_id, spool_bytes, staging_bytes, status FROM media_quota_reservation WHERE operation_id=?", operationId);
        if (!prior.isEmpty()) {
            var row = prior.get(0);
            if (account.equals(row.get("account_id")) && spoolBytes == ((Number) row.get("spool_bytes")).longValue()
                    && stagingBytes == ((Number) row.get("staging_bytes")).longValue() && "HELD".equals(row.get("status"))) return true;
            throw new IllegalStateException("Conflicting quota reservation");
        }
        int changed = jdbc.update("""
                UPDATE media_quota_account q SET reserved_bytes=reserved_bytes+?, updated_at=?
                WHERE account_id=? AND ? <= max_bytes-published_bytes-reserved_bytes
                  AND EXISTS (SELECT 1 FROM media_storage_operation o WHERE o.operation_id=? AND o.media_id=?
                    AND o.generation=? AND o.attempt_token=? AND o.operation_type='UPLOAD'
                    AND o.status='RECEIVING' AND o.accounting_status='PENDING')
                """, total, now, account, total, operationId, mediaId, generation, token);
        if (changed != 1) return false;
        jdbc.update("""
                INSERT INTO media_quota_reservation(operation_id, account_id, spool_bytes, staging_bytes, status, created_at, updated_at)
                VALUES (?,?,?,?,'HELD',?,?)
                """, operationId, account, spoolBytes, stagingBytes, now, now);
        return true;
    }

    /**
     * Atomically applies a verified publication and its quota transfer. Caller must own the per-Media
     * mutex, verify canonical bytes/durability immediately before this call, and commit the transaction.
     * Use a dedicated transaction without a previously loaded or dirty Media entity: this method uses
     * JDBC updates and does not synchronize an existing JPA persistence context.
     * Spool reservation remains held until a separate verified spool cleanup.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public boolean finalizeUpload(long mediaId, UUID operationId, long generation, UUID token,
                                  MediaStorage.StoredObject verifiedCanonical, LocalDateTime now) {
        Objects.requireNonNull(verifiedCanonical, "verifiedCanonical");
        Objects.requireNonNull(now, "now");
        requireMutexThroughCommit(mediaId);
        if (!lock(mediaId, operationId)) return false;
        var operations = jdbc.queryForList("""
                SELECT status, accounting_status FROM media_storage_operation
                WHERE operation_id=? AND media_id=? AND generation=? AND attempt_token=? AND operation_type='UPLOAD'
                  AND object_key=? AND expected_size=? AND expected_sha256=? AND content_type=?
                """, operationId, mediaId, generation, token, verifiedCanonical.objectKey(), verifiedCanonical.size(),
                verifiedCanonical.sha256(), verifiedCanonical.contentType());
        if (operations.isEmpty()) return false;
        var operation = operations.get(0);
        if ("FINALIZED".equals(operation.get("status")) && "APPLIED".equals(operation.get("accounting_status"))) {
            Integer matching = jdbc.queryForObject("""
                    SELECT count(*) FROM media WHERE media_id=? AND upload_status='AVAILABLE'
                      AND storage_provider='LOCAL_VPS' AND object_key=? AND storage_size_bytes=?
                      AND storage_sha256=? AND mime_type=?
                    """, Integer.class, mediaId, verifiedCanonical.objectKey(), verifiedCanonical.size(),
                    verifiedCanonical.sha256(), verifiedCanonical.contentType());
            return matching != null && matching == 1;
        }
        if (!"PREPARED".equals(operation.get("status")) || !"PENDING".equals(operation.get("accounting_status"))) return false;
        return applyUploadFinalization(mediaId, operationId, generation, token, verifiedCanonical, now);
    }

    /** Check PREPARED while holding the Media mutex; caller keeps the mutex across publication. */
    @Transactional(propagation = Propagation.MANDATORY)
    public boolean uploadPublishable(long mediaId, UUID operationId, long generation, UUID token,
                                     String objectKey, String contentType, MediaStorage.StagedObject staged) {
        Objects.requireNonNull(staged, "staged");
        requireMutexThroughCommit(mediaId);
        if (!lock(mediaId, operationId)) return false;
        UUID stagingToken;
        try { stagingToken = UUID.fromString(staged.token()); }
        catch (IllegalArgumentException | NullPointerException e) { return false; }
        Integer count = jdbc.queryForObject("""
                SELECT count(*) FROM media_storage_operation o JOIN media m ON m.media_id=o.media_id
                WHERE o.operation_id=? AND o.media_id=? AND o.generation=? AND o.attempt_token=?
                  AND o.operation_type='UPLOAD' AND o.status='PREPARED' AND o.accounting_status='PENDING'
                  AND o.object_key=? AND o.content_type=? AND o.staging_token=? AND o.expected_size=? AND o.expected_sha256=?
                  AND COALESCE(m.upload_status,'PENDING') IN ('PENDING','UPLOADING','FAILED')
                  AND (m.object_key IS NULL OR m.object_key=o.object_key)
                  AND EXISTS (SELECT 1 FROM media_quota_reservation r JOIN media_quota_account q ON q.account_id=r.account_id
                      WHERE r.operation_id=o.operation_id AND r.status='HELD'
                        AND r.staging_bytes >= o.expected_size AND q.reserved_bytes >= r.staging_bytes
                        AND o.expected_size <= q.max_bytes-q.published_bytes-(q.reserved_bytes-r.staging_bytes))
                """, Integer.class, operationId, mediaId, generation, token, objectKey, contentType,
                stagingToken, staged.size(), staged.sha256());
        return count != null && count == 1;
    }

    private void requireMutexThroughCommit(long mediaId) {
        if (!operationLock.heldByCurrentThread(mediaId)) throw new IllegalStateException("Media mutex required for upload finalize");
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override public void beforeCommit(boolean readOnly) {
                if (!operationLock.heldByCurrentThread(mediaId)) throw new IllegalStateException("Media mutex released before finalize commit");
            }
        });
    }

    private boolean applyUploadFinalization(long mediaId, UUID operationId, long generation, UUID token,
                                            MediaStorage.StoredObject verifiedCanonical, LocalDateTime now) {
        var mediaRows = jdbc.queryForList("""
                SELECT upload_status, object_key, media_source, retention_class FROM media WHERE media_id=?
                """, mediaId);
        var row = mediaRows.get(0);
        Object currentStatus = row.get("upload_status");
        if (currentStatus != null && !java.util.Set.of("PENDING", "UPLOADING", "FAILED").contains(currentStatus)) return false;
        if (row.get("object_key") != null && !row.get("object_key").equals(verifiedCanonical.objectKey())) return false;

        var reservations = jdbc.queryForList("SELECT account_id FROM media_quota_reservation WHERE operation_id=?", operationId);
        if (reservations.isEmpty()) return false;
        String account = (String) reservations.get(0).get("account_id");
        var accounts = jdbc.queryForList("SELECT account_id FROM media_quota_account WHERE account_id=? FOR UPDATE", account);
        if (accounts.isEmpty()) return false;
        var lockedReservations = jdbc.queryForList("""
                SELECT spool_bytes, staging_bytes, status FROM media_quota_reservation WHERE operation_id=? AND account_id=? FOR UPDATE
                """, operationId, account);
        if (lockedReservations.isEmpty()) return false;
        var reservation = lockedReservations.get(0);
        long stageBytes = ((Number) reservation.get("staging_bytes")).longValue();
        long spoolBytes = ((Number) reservation.get("spool_bytes")).longValue();
        if (!"HELD".equals(reservation.get("status")) || verifiedCanonical.size() < 0 || stageBytes < verifiedCanonical.size()) return false;

        int accountChanged = jdbc.update("""
                UPDATE media_quota_account SET reserved_bytes=reserved_bytes-?, published_bytes=published_bytes+?, updated_at=?
                WHERE account_id=? AND reserved_bytes>=? AND ? <= max_bytes-published_bytes-(reserved_bytes-?)
                """, stageBytes, verifiedCanonical.size(), now, account, stageBytes, verifiedCanonical.size(), stageBytes);
        if (accountChanged != 1) return false;
        int reservationChanged = jdbc.update("""
                UPDATE media_quota_reservation SET staging_bytes=0, status=?, updated_at=?
                WHERE operation_id=? AND account_id=? AND status='HELD' AND staging_bytes=? AND spool_bytes=?
                """, spoolBytes == 0 ? "RELEASED" : "HELD", now, operationId, account, stageBytes, spoolBytes);
        if (reservationChanged != 1) throw new IllegalStateException("Reservation changed during finalization");

        Media retention = new Media();
        retention.setMediaSource((String) row.get("media_source"));
        retention.setRetentionClass((String) row.get("retention_class"));
        retention.setUploadedAt(now);
        LocalDateTime expiry = MediaRetentionPolicy.expiry(retention);
        int mediaChanged = jdbc.update("""
                UPDATE media SET object_key=?, file_path=?, storage_url=NULL, mime_type=?, file_size=?,
                    storage_provider='LOCAL_VPS', storage_sha256=?, storage_size_bytes=?, storage_migrated_at=NULL,
                    upload_status='AVAILABLE', upload_error=NULL, uploaded_at=?, captured_at=COALESCE(captured_at,?),
                    expires_at=?, deleted_at=NULL
                WHERE media_id=? AND COALESCE(upload_status,'PENDING') IN ('PENDING','UPLOADING','FAILED')
                  AND (object_key IS NULL OR object_key=?)
                """, verifiedCanonical.objectKey(), verifiedCanonical.objectKey().length() <= 255 ? verifiedCanonical.objectKey() : null,
                verifiedCanonical.contentType(), verifiedCanonical.size(), verifiedCanonical.sha256(), verifiedCanonical.size(),
                now, now, expiry, mediaId, verifiedCanonical.objectKey());
        if (mediaChanged != 1) throw new IllegalStateException("Media changed during finalization");
        int operationChanged = jdbc.update("""
                UPDATE media_storage_operation SET status='FINALIZED', accounting_status='APPLIED', updated_at=?,
                    completed_at=?, accounting_applied_at=?
                WHERE operation_id=? AND media_id=? AND generation=? AND attempt_token=?
                  AND operation_type='UPLOAD' AND status='PREPARED' AND accounting_status='PENDING'
                """, now, now, now, operationId, mediaId, generation, token);
        if (operationChanged != 1) throw new IllegalStateException("Operation changed during finalization");
        return true;
    }

    private boolean lock(long mediaId, UUID operationId) {
        if (!Boolean.TRUE.equals(jdbc.query("SELECT media_id FROM media WHERE media_id=? FOR UPDATE", (org.springframework.jdbc.core.ResultSetExtractor<Boolean>) rs -> rs.next(), mediaId))) return false;
        return Boolean.TRUE.equals(jdbc.query("SELECT operation_id FROM media_storage_operation WHERE media_id=? AND operation_id=? FOR UPDATE",
                (org.springframework.jdbc.core.ResultSetExtractor<Boolean>) rs -> rs.next(), mediaId, operationId));
    }
}
