package com.hsmibot.media.service;

import com.hsmibot.media.repository.MediaStorageOperationTransitions;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.time.LocalDateTime;
import java.util.UUID;

/** Holds the shared Media mutex through canonical inspection and finalization transaction commit. */
@Service
public class MediaUploadFinalizer {
    private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(MediaUploadFinalizer.class);
    private final MediaOperationLock operationLock;
    private final MediaStorage storage;
    private final MediaStorageOperationTransitions transitions;
    private final TransactionTemplate write;

    public MediaUploadFinalizer(MediaOperationLock operationLock, MediaStorage storage,
                                MediaStorageOperationTransitions transitions, PlatformTransactionManager manager) {
        this.operationLock = operationLock; this.storage = storage; this.transitions = transitions;
        this.write = new TransactionTemplate(manager);
    }

    /** The caller must have published and fsynced the object; this method verifies bytes but does not publish. */
    public boolean finalizePublished(long mediaId, UUID operationId, long generation, UUID token,
                                     MediaStorage.StoredObject expected, LocalDateTime now) throws IOException {
        if (TransactionSynchronizationManager.isActualTransactionActive())
            throw new IllegalStateException("Upload finalizer must acquire its mutex before starting a transaction");
        try {
            return operationLock.withLock(mediaId, () -> {
                final MediaStorage.StoredObject verified;
                try { verified = storage.inspect(expected.objectKey(), expected.contentType()); }
                catch (IOException e) { throw new UncheckedIOException(e); }
                if (!verified.equals(expected)) throw new IllegalStateException("Canonical object evidence does not match");
                return Boolean.TRUE.equals(write.execute(status ->
                        transitions.finalizeUpload(mediaId, operationId, generation, token, verified, now)));
            });
        } catch (UncheckedIOException e) { throw e.getCause(); }
    }

    /** Holds the same mutex across PREPARED preflight, no-replace publication and DB commit. */
    public boolean publishAndFinalize(long mediaId, UUID operationId, long generation, UUID token,
                                      String objectKey, String contentType, MediaStorage.StagedObject staged,
                                      LocalDateTime now) throws IOException {
        return publishAndFinalize(mediaId,operationId,generation,token,objectKey,contentType,staged,now,()->{});
    }

    /** Guard runs inside each short transaction, before the ledger transition. */
    public boolean publishAndFinalize(long mediaId, UUID operationId, long generation, UUID token,
                                      String objectKey, String contentType, MediaStorage.StagedObject staged,
                                      LocalDateTime now, Runnable ownershipGuard) throws IOException {
        java.util.Objects.requireNonNull(ownershipGuard);
        if (TransactionSynchronizationManager.isActualTransactionActive())
            throw new IllegalStateException("Upload finalizer must acquire its mutex before starting a transaction");
        try {
            return operationLock.withLock(mediaId, () -> {
                if (!Boolean.TRUE.equals(write.execute(status -> { ownershipGuard.run(); return transitions.uploadPublishable(
                        mediaId, operationId, generation, token, objectKey, contentType, staged); }))) return false;
                var expected = new MediaStorage.StoredObject(objectKey, contentType, staged.size(), staged.sha256());
                final MediaStorage.StoredObject published, verified;
                try {
                    published = storage.publish(objectKey, contentType, staged);
                    verified = storage.inspect(objectKey, contentType);
                } catch (IOException e) { throw new UncheckedIOException(e); }
                if (!expected.equals(published) || !expected.equals(verified))
                    throw new IllegalStateException("Canonical object evidence does not match");
                boolean committed = Boolean.TRUE.equals(write.execute(status -> { ownershipGuard.run(); return
                        transitions.finalizeUpload(mediaId, operationId, generation, token, verified, now); }));
                if (committed) {
                    try { storage.cleanup(staged.token()); }
                    catch (IOException | RuntimeException cleanupFailure) {
                        log.warn("Finalized Media {} staging cleanup incomplete ({})", mediaId, cleanupFailure.getClass().getSimpleName());
                    }
                }
                return committed;
            });
        } catch (UncheckedIOException e) { throw e.getCause(); }
    }
}
