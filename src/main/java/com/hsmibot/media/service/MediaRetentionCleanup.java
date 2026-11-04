package com.hsmibot.media.service;

import com.hsmibot.media.entity.Media;
import com.hsmibot.media.repository.MediaRepository;
import com.hsmibot.media.repository.MediaStorageOperationRepository;
import com.hsmibot.media.repository.MediaUploadIntentRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.domain.PageRequest;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import java.time.*;
import java.util.*;

/**
 * Daily removal of expired ROBOT_EVENT evidence from local VPS storage. Disabled by default and dry-run until both
 * switches are set. Each media is handled in its own transaction holding the Media row lock across the bounded
 * Storage call (as uploads do), so a concurrent pin or upload waits; eligibility is re-checked under that lock.
 * Metadata becomes DELETED only after Storage confirmed it; a failure only records the attempt and is retried.
 */
@Component
public class MediaRetentionCleanup {
    private static final Logger log = LoggerFactory.getLogger(MediaRetentionCleanup.class);
    private static final Set<String> FINISHED = Set.of("COMPLETED", "FAILED", "CANCELLED");
    private static final Set<String> STEP_DONE = Set.of("COMPLETED", "FAILED", "CANCELLED", "SKIPPED");
    public record Report(int candidates, int deleted, int failed, boolean dryRun) {}
    private final MediaRepository media;
    private final MediaUploadIntentRepository intents;
    private final MediaStorageOperationRepository operations;
    private final MediaStorage storage;
    private final Clock clock;
    private final TransactionTemplate read, write;
    private final MediaOperationLock operationLock;
    private final boolean enabled, dryRun;
    private final int batchSize;

    public MediaRetentionCleanup(MediaRepository media, MediaUploadIntentRepository intents, MediaStorageOperationRepository operations,
                                 MediaStorage storage, Clock clock, PlatformTransactionManager manager, MediaOperationLock operationLock,
                                 @Value("${app.media.retention.enabled:false}") boolean enabled,
                                 @Value("${app.media.retention.dry-run:true}") boolean dryRun,
                                 @Value("${app.media.retention.batch-size:50}") int batchSize) {
        if (batchSize < 1 || batchSize > 500) throw new IllegalStateException("app.media.retention.batch-size must be 1..500");
        this.media = media; this.intents = intents; this.operations = operations; this.storage = storage; this.clock = clock;
        this.enabled = enabled; this.dryRun = dryRun; this.batchSize = batchSize; this.operationLock = operationLock;
        read = new TransactionTemplate(manager); read.setReadOnly(true);
        write = new TransactionTemplate(manager);
    }

    @Configuration(proxyBeanMethods = false)
    static class Scheduling {
        // Storage calls must never delay the MQTT outbox on Boot's shared scheduler.
        @Bean(name = "mediaRetentionScheduler", defaultCandidate = false)
        ThreadPoolTaskScheduler mediaRetentionScheduler() {
            var scheduler = new ThreadPoolTaskScheduler();
            scheduler.setPoolSize(1); scheduler.setThreadNamePrefix("media-retention-");
            return scheduler;
        }
    }

    @Scheduled(cron = "${app.media.retention.cron:0 30 3 * * *}", zone = "${app.media.retention.zone:Asia/Ho_Chi_Minh}",
            scheduler = "mediaRetentionScheduler")
    public void scheduled() {
        if (!enabled) return;
        var report = run(LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC), dryRun);
        log.info("Media retention: {} due, {} deleted, {} failed{}", report.candidates(), report.deleted(), report.failed(),
                report.dryRun() ? " (dry run, nothing deleted)" : "");
    }

    /** One bounded batch, oldest untried first; safe to repeat. {@code now} is UTC like every Media timestamp. */
    public Report run(LocalDateTime now, boolean dryRun) {
        if (!dryRun && TransactionSynchronizationManager.isActualTransactionActive()) throw new IllegalStateException("Retention must acquire its mutex before starting a transaction");
        var due = Objects.requireNonNull(read.execute(s -> media.retentionDue(now, PageRequest.of(0, batchSize))));
        int candidates = 0, deleted = 0, failed = 0;
        for (var id : due) {
            if (dryRun) { if (Boolean.TRUE.equals(read.execute(s -> media.findById(id).filter(m -> eligible(m, now)).isPresent()))) candidates++; continue; }
            var outcome = operationLock.withLock(id, () -> write.execute(s -> remove(id, now)));
            if (outcome == null) continue;
            candidates++;
            if (outcome) deleted++; else failed++;
        }
        return new Report(candidates, deleted, failed, dryRun);
    }

    /** null: no longer eligible; true: removed from Storage and marked DELETED; false: Storage failed, retry later. */
    private Boolean remove(Long id, LocalDateTime now) {
        var m = media.lockById(id).orElse(null);
        if (m == null || !eligible(m, now)) return null;
        var intent = intents.lockByMediaId(id).orElse(null);
        if (intent != null && !"FINALIZED".equals(intent.getStatus())) return null;
        if (operations.lockByMediaId(id).stream().anyMatch(o ->
                !"FINALIZED".equals(o.getStatus()) && !"ABORTED".equals(o.getStatus()))) return null;
        try {
            storage.delete(m.getObjectKey());
            m.setUploadStatus("DELETED"); m.setDeletedAt(now); m.setStorageUrl(null); m.setCleanupAttemptedAt(now);
            log.info("Media {} removed by retention ({})", id, m.getRetentionClass() == null ? "UNCLASSIFIED" : m.getRetentionClass());
            return true;
        } catch (Exception e) {
            // Keep AVAILABLE metadata; never claim a deletion Storage did not confirm. No URLs or keys in the log.
            m.setCleanupAttemptedAt(now);
            log.warn("Media {} retention delete failed ({}); will retry", id, e.getClass().getSimpleName());
            return false;
        }
    }

    /**
     * Robot-created, unpinned, stored, expired and no longer in use: its Mission has ended and its step is done, so it
     * is neither uploading nor awaiting face analysis nor part of a running workflow.
     */
    static boolean eligible(Media m, LocalDateTime now) {
        // Both the stored expiry and the current policy must have passed: an edited timestamp cannot delete early.
        var policy = MediaRetentionPolicy.expiry(m);
        if (!"LOCAL_VPS".equals(m.getStorageProvider()) || !MediaRetentionPolicy.ROBOT_EVENT.equals(m.getMediaSource()) || m.isPinned() || !"AVAILABLE".equals(m.getUploadStatus())
                || m.getObjectKey() == null || m.getExpiresAt() == null || m.getExpiresAt().isAfter(now)
                || policy == null || policy.isAfter(now)) return false;
        var event = m.getMissionEvent();
        if (event == null || event.getMission() == null || !FINISHED.contains(event.getMission().getStatus())) return false;
        return event.getMissionStep() == null || STEP_DONE.contains(event.getMissionStep().getStatus());
    }
}
