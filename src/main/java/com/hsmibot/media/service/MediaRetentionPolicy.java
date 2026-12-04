package com.hsmibot.media.service;

import com.hsmibot.media.entity.Media;
import com.hsmibot.media.repository.MediaRepository;
import org.springframework.stereotype.Component;
import java.time.LocalDateTime;
import java.util.*;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * The single place that decides whether, and when, a media file may be deleted automatically. Only media the Robot
 * created by itself for a detection event (ROBOT_EVENT, recorded where the Media row is reserved) ever expires;
 * user-requested captures, face registration and media of unknown origin never do. Retention counts from the
 * successful upload. Pinning is checked by the cleanup job, so an expiry never overrides it.
 */
@Component
public class MediaRetentionPolicy {
    public static final String ROBOT_EVENT = "ROBOT_EVENT", USER_REQUEST = "USER_REQUEST", FACE_REGISTRATION = "FACE_REGISTRATION";
    /** Days kept after upload, per event classification. */
    static final Map<String, Integer> DAYS = Map.of("KNOWN", 3, "UNKNOWN", 14, "UNVERIFIED", 7, "FIRE", 14, "MOTION", 3, "PERSON", 14);
    /** ROBOT_EVENT evidence whose event was never classified (e.g. analysis skipped). */
    static final int UNCLASSIFIED_DAYS = 7;
    private final MediaRepository media;
    private final MediaOperationLock operationLock;
    public MediaRetentionPolicy(MediaRepository media, MediaOperationLock operationLock) { this.media = media; this.operationLock = operationLock; }

    /** When this media may be deleted automatically, or null when it must be kept. */
    public static LocalDateTime expiry(Media m) {
        if (!ROBOT_EVENT.equals(m.getMediaSource()) || m.getUploadedAt() == null) return null;
        return m.getUploadedAt().plusDays(m.getRetentionClass() == null ? UNCLASSIFIED_DAYS : DAYS.get(m.getRetentionClass()));
    }
    public static void refresh(Media m) { m.setExpiresAt(expiry(m)); }

    /** Records the event classification of Robot evidence (e.g. the face recognition status) in the caller's transaction. */
    public void classify(Collection<Long> mediaIds, String retentionClass) {
        if (!DAYS.containsKey(retentionClass)) throw new IllegalArgumentException("Unknown retention class " + retentionClass);
        var ids = mediaIds.stream().distinct().sorted().toList();
        if (!TransactionSynchronizationManager.isSynchronizationActive() || ids.stream().anyMatch(id -> !operationLock.heldByCurrentThread(id)))
            throw new IllegalStateException("Media mutexes and transaction required for retention classification");
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override public void beforeCommit(boolean readOnly) {
                if (ids.stream().anyMatch(id -> !operationLock.heldByCurrentThread(id)))
                    throw new IllegalStateException("Media mutex released before retention classification commit");
            }
        });
        for (var id : ids)
            media.lockById(id).filter(m -> ROBOT_EVENT.equals(m.getMediaSource()) && !"DELETED".equals(m.getUploadStatus())).ifPresent(m -> {
                m.setRetentionClass(retentionClass);
                refresh(m);
            });
    }
}
