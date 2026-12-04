package com.hsmibot.media.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import com.hsmibot.media.repository.MediaStorageOperationTransitions;
import com.hsmibot.media.service.MediaOperationLock;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.io.IOException;
import java.nio.file.NoSuchFileException;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/** Reconciles upload ledger state while the storage root lock is held, before the upload filter opens. */
@Component
public class MediaUploadRecovery implements ApplicationRunner {
    private static final Logger log = LoggerFactory.getLogger(MediaUploadRecovery.class);

    private record Pending(long mediaId, UUID operationId, long generation, UUID attemptToken, UUID stagingToken,
                          String operationType, String objectKey, String status, Long expectedSize,
                          String expectedSha256, String contentType, Long deviceId, Long inode, String mountIdentity) {}

    private final JdbcTemplate jdbc;
    private final MediaStorage storage;
    private final MediaStorageOperationTransitions transitions;
    private final MediaUploadFinalizer finalizer;
    private final MediaUploadAdmission admission;
    private final MediaUploadReadiness readiness;
    private final MediaOperationLock operationLock;
    private final TransactionTemplate transaction;
    private volatile boolean scheduledEnabled = true;

    public MediaUploadRecovery(JdbcTemplate jdbc, MediaStorage storage, MediaStorageOperationTransitions transitions,
                               MediaUploadFinalizer finalizer, MediaUploadAdmission admission,
                               MediaUploadReadiness readiness, MediaOperationLock operationLock,
                               PlatformTransactionManager manager) {
        this.jdbc=jdbc;
        this.storage=storage;
        this.transitions=transitions;
        this.finalizer=finalizer;
        this.admission=admission;
        this.readiness=readiness;
        this.operationLock=operationLock;
        this.transaction=new TransactionTemplate(manager);
    }

    @Autowired(required = false)
    void setScheduledEnabled(@Value("${app.media.recovery.scheduled-enabled:true}") boolean scheduledEnabled) {
        this.scheduledEnabled = scheduledEnabled;
    }

    @Override public void run(ApplicationArguments args) throws Exception {
        admission.initializeQuotaAccount();
        Integer legacyPending=jdbc.queryForObject("""
                select count(*) from media_upload_intent where status in ('RECEIVING','PREPARED','CONFLICT')
                """,Integer.class);
        if(legacyPending!=null && legacyPending>0) {
            log.error("Media upload admission remains closed: {} legacy upload intent(s) require manual reconciliation",legacyPending);
            return;
        }
        // FINALIZED ledger rows are already durable; spool/staging cleanup belongs to the
        // bounded @Scheduled retry. Re-walking every FINALIZED row here blocks ApplicationReady
        // (readiness stays OUT_OF_SERVICE) once the table grows past a few dozen rows.
        List<Pending> pending=jdbc.query("""
                select media_id,operation_id,generation,attempt_token,staging_token,operation_type,object_key,status,
                       expected_size,expected_sha256,content_type,device_id,inode,mount_identity
                from media_storage_operation
                where (operation_type='UPLOAD' and status in ('RECEIVING','PREPARED','CONFLICT'))
                   or (operation_type='DELETE' and status in ('DELETE_PREPARED','CONFLICT'))
                order by media_id,generation
                """,(rs,row)->new Pending(rs.getLong("media_id"),rs.getObject("operation_id",UUID.class),
                rs.getLong("generation"),rs.getObject("attempt_token",UUID.class),rs.getObject("staging_token",UUID.class),
                rs.getString("operation_type"),rs.getString("object_key"),rs.getString("status"),
                rs.getObject("expected_size")==null?null:rs.getLong("expected_size"),
                rs.getString("expected_sha256"),rs.getString("content_type"),
                rs.getObject("device_id")==null?null:rs.getLong("device_id"),
                rs.getObject("inode")==null?null:rs.getLong("inode"),rs.getString("mount_identity")));
        for(Pending operation:pending) {
            try {
                reconcile(operation);
            } catch(IOException | RuntimeException failure) {
                log.error("Media operation {} recovery is incomplete ({}); Backend will keep it fenced and retry",
                        operation.operationId(),failure.getClass().getSimpleName());
            }
        }
        readiness.markReady();
        log.info("Media upload admission enabled after reconciling {} ledger operation(s)",pending.size());
    }

    /** Retry transient filesystem/DB failures without requiring an operator to restart the Backend. */
    @Scheduled(fixedDelayString = "${app.media.recovery.retry-ms:30000}",
            initialDelayString = "${app.media.recovery.initial-delay-ms:30000}")
    public void retryPending() {
        if (!scheduledEnabled || !readiness.isReady()) return;
        List<Pending> pending = jdbc.query("""
                select media_id,operation_id,generation,attempt_token,staging_token,operation_type,object_key,status,
                       expected_size,expected_sha256,content_type,device_id,inode,mount_identity
                from media_storage_operation
                where (operation_type='UPLOAD' and status in ('PREPARED','FINALIZED'))
                   or (operation_type='DELETE' and status='DELETE_PREPARED')
                order by updated_at,media_id,generation limit 100
                """, this::mapPending);
        for (Pending snapshot : pending) {
            try {
                operationLock.withLock(snapshot.mediaId(), () -> {
                    Pending current = jdbc.query("""
                            select media_id,operation_id,generation,attempt_token,staging_token,operation_type,object_key,status,
                                   expected_size,expected_sha256,content_type,device_id,inode,mount_identity
                            from media_storage_operation where operation_id=? and media_id=?
                            """, this::mapPending, snapshot.operationId(), snapshot.mediaId())
                            .stream().findFirst().orElse(null);
                    if (current == null || !Set.of("PREPARED", "FINALIZED", "DELETE_PREPARED").contains(current.status())) return null;
                    try {
                        reconcile(current);
                    } catch (IOException e) {
                        throw new java.io.UncheckedIOException(e);
                    }
                    return null;
                });
            } catch (RuntimeException failure) {
                log.warn("Media operation {} recovery retry failed ({}); will retry",
                        snapshot.operationId(), failure.getClass().getSimpleName());
            }
        }
    }

    private Pending mapPending(java.sql.ResultSet rs, int row) throws java.sql.SQLException {
        return new Pending(rs.getLong("media_id"),rs.getObject("operation_id",UUID.class),
                rs.getLong("generation"),rs.getObject("attempt_token",UUID.class),rs.getObject("staging_token",UUID.class),
                rs.getString("operation_type"),rs.getString("object_key"),rs.getString("status"),
                rs.getObject("expected_size")==null?null:rs.getLong("expected_size"),rs.getString("expected_sha256"),
                rs.getString("content_type"),rs.getObject("device_id")==null?null:rs.getLong("device_id"),
                rs.getObject("inode")==null?null:rs.getLong("inode"),rs.getString("mount_identity"));
    }

    private void reconcile(Pending op) throws IOException {
        var attempt=new MediaUploadAdmission.Attempt(op.mediaId(),op.operationId(),op.generation(),op.attemptToken(),
                op.stagingToken(),op.objectKey());
        switch(op.status()) {
            case "RECEIVING" -> recoverReceiving(op);
            case "PREPARED" -> recoverPrepared(op);
            case "DELETE_PREPARED" -> recoverDelete(op);
            case "FINALIZED" -> {
                if("UPLOAD".equals(op.operationType())) {
                    storage.cleanup(op.stagingToken().toString());
                    admission.finishRequest(attempt);
                }
            }
            case "CONFLICT" -> {
                if("UPLOAD".equals(op.operationType()))admission.finishRequest(attempt);
            }
            default -> throw new IllegalStateException("Unexpected upload recovery state "+op.status());
        }
    }

    private void recoverReceiving(Pending op) throws IOException {
        if(storage.exists(op.objectKey())) {
            markConflict(op);
            log.error("Media upload {} has a canonical object while still RECEIVING; preserved for review",op.operationId());
            return;
        }
        storage.cleanup(op.stagingToken().toString());
        if(!Boolean.TRUE.equals(transaction.execute(tx->transitions.abortReceivingUpload(
                op.mediaId(),op.operationId(),op.generation(),op.attemptToken(),now()))))
            throw new IllegalStateException("Unable to abort interrupted RECEIVING upload "+op.operationId());
        var attempt=new MediaUploadAdmission.Attempt(op.mediaId(),op.operationId(),op.generation(),op.attemptToken(),
                op.stagingToken(),op.objectKey());
        admission.finishRequest(attempt);
        log.info("Aborted interrupted RECEIVING media upload {}",op.operationId());
    }

    private void recoverPrepared(Pending op) throws IOException {
        if(op.expectedSize()==null || op.expectedSha256()==null || op.contentType()==null) {
            markConflict(op);
            return;
        }
        var expected=new MediaStorage.StoredObject(op.objectKey(),op.contentType(),op.expectedSize(),op.expectedSha256());
        if(storage.exists(op.objectKey())) {
            var canonical=storage.inspect(op.objectKey(),op.contentType());
            if(!expected.equals(canonical)) {
                markConflict(op);
                log.error("Prepared Media upload {} has mismatched canonical bytes; preserved for review",op.operationId());
                return;
            }
            if(!finalizer.finalizePublished(op.mediaId(),op.operationId(),op.generation(),op.attemptToken(),expected,now())) {
                markConflict(op);
                return;
            }
            storage.cleanup(op.stagingToken().toString());
        } else {
            final MediaStorage.StagedObject staged;
            try {
                staged=storage.inspectStaging(op.stagingToken().toString());
            } catch(NoSuchFileException missing) {
                markConflict(op);
                log.error("Prepared Media upload {} has neither staging nor canonical bytes; preserved for review",op.operationId());
                return;
            }
            if(staged.size()!=expected.size() || !staged.sha256().equals(expected.sha256())) {
                markConflict(op);
                log.error("Prepared Media upload {} has mismatched staged bytes; preserved for review",op.operationId());
                return;
            }
            if(!finalizer.publishAndFinalize(op.mediaId(),op.operationId(),op.generation(),op.attemptToken(),
                    op.objectKey(),op.contentType(),staged,now())) {
                markConflict(op);
                return;
            }
        }
        admission.finishRequest(new MediaUploadAdmission.Attempt(op.mediaId(),op.operationId(),op.generation(),
                op.attemptToken(),op.stagingToken(),op.objectKey()));
        log.info("Recovered PREPARED media upload {}",op.operationId());
    }

    private void markConflict(Pending op) throws IOException {
        if(!Boolean.TRUE.equals(transaction.execute(tx->transitions.markUploadConflict(
                op.mediaId(),op.operationId(),op.generation(),op.attemptToken(),now()))))
            throw new IllegalStateException("Unable to fence ambiguous media upload "+op.operationId());
        admission.finishRequest(new MediaUploadAdmission.Attempt(op.mediaId(),op.operationId(),op.generation(),
                op.attemptToken(),op.stagingToken(),op.objectKey()));
    }

    private void recoverDelete(Pending op) throws IOException {
        if(op.expectedSize()==null || op.expectedSha256()==null || op.contentType()==null ||
                op.deviceId()==null || op.inode()==null || op.mountIdentity()==null)
            throw new IllegalStateException("Prepared Media deletion is missing filesystem evidence "+op.operationId());
        var expectedObject=new MediaStorage.StoredObject(op.objectKey(),op.contentType(),op.expectedSize(),op.expectedSha256());
        var expected=new MediaStorage.DeleteEvidence(expectedObject,op.deviceId(),op.inode(),op.mountIdentity());
        operationLock.withLock(op.mediaId(),()->{
            try {
                if(!operationLock.awaitStreamsClosed(op.mediaId(),1000)) {
                    log.info("Recovered Media deletion {} deferred: download stream active",op.operationId());
                    return null;
                }
                if(storage.exists(op.objectKey())) {
                    var current=storage.inspectForDelete(op.objectKey(),op.contentType());
                    if(!expected.equals(current)) {
                        markDeleteConflict(op);
                        log.error("Prepared Media delete {} has changed canonical evidence; preserved for review",op.operationId());
                        return null;
                    }
                    storage.delete(op.objectKey());
                }
                if(storage.exists(op.objectKey()))throw new IOException("Media object remains after recovery unlink");
                Boolean finalized=transaction.execute(tx->transitions.finalizeDelete(op.mediaId(),op.operationId(),
                        op.generation(),op.attemptToken(),expected,now()));
                if(!Boolean.TRUE.equals(finalized))
                    throw new IllegalStateException("Unable to finalize recovered Media deletion "+op.operationId());
                log.info("Recovered Media deletion {}",op.operationId());
                return null;
            } catch(IOException e) {
                throw new java.io.UncheckedIOException(e);
            }
        });
    }

    private void markDeleteConflict(Pending op) {
        if(!Boolean.TRUE.equals(transaction.execute(tx->transitions.markDeleteConflict(
                op.mediaId(),op.operationId(),op.generation(),op.attemptToken(),now()))))
            throw new IllegalStateException("Unable to fence ambiguous Media deletion "+op.operationId());
    }

    private static LocalDateTime now() {
        return LocalDateTime.now(ZoneOffset.UTC);
    }
}
