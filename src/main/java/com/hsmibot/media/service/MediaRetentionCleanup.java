package com.hsmibot.media.service;

import com.hsmibot.media.entity.Media;
import com.hsmibot.media.repository.MediaRepository;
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
    private final MediaService mediaService;
    private final com.hsmibot.face.live.repository.LiveRecognitionEventRepository liveEvents;
    private final com.hsmibot.fire.live.repository.LiveFireEventRepository liveFireEvents;
    private final com.hsmibot.alert.repository.AlertEvidenceRepository evidence;
    private final Clock clock;
    private final TransactionTemplate read;
    private final boolean enabled, dryRun;
    private final int batchSize;

    public MediaRetentionCleanup(MediaRepository media, MediaService mediaService,
                                 com.hsmibot.face.live.repository.LiveRecognitionEventRepository liveEvents,
                                 com.hsmibot.fire.live.repository.LiveFireEventRepository liveFireEvents,
                                 com.hsmibot.alert.repository.AlertEvidenceRepository evidence,
                                 Clock clock, PlatformTransactionManager manager,
                                 @Value("${app.media.retention.enabled:false}") boolean enabled,
                                 @Value("${app.media.retention.dry-run:true}") boolean dryRun,
                                 @Value("${app.media.retention.batch-size:50}") int batchSize) {
        if (batchSize < 1 || batchSize > 500) throw new IllegalStateException("app.media.retention.batch-size must be 1..500");
        this.media = media; this.mediaService=mediaService; this.liveEvents=liveEvents;
        this.liveFireEvents=liveFireEvents; this.evidence=evidence; this.clock = clock;
        this.enabled = enabled; this.dryRun = dryRun; this.batchSize = batchSize;
        read = new TransactionTemplate(manager); read.setReadOnly(true);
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
            if (dryRun) { if (Boolean.TRUE.equals(read.execute(s -> media.findById(id).filter(m -> eligibleForCleanup(m, now)).isPresent()))) candidates++; continue; }
            var outcome = mediaService.deleteForRetention(id,now);
            if (outcome == null) continue;
            candidates++;
            if (outcome) {
                deleted++;
                log.info("Media {} removed by retention",id);
            } else {
                failed++;
                log.warn("Media {} retention delete failed; will retry",id);
            }
        }
        return new Report(candidates, deleted, failed, dryRun);
    }

    /**
     * Robot-created, unpinned, stored, expired and no longer in use: its Mission has ended and its step is done, so it
     * is neither uploading nor awaiting face analysis nor part of a running workflow.
     */
    private boolean eligibleForCleanup(Media m, LocalDateTime now) {
        boolean live=(liveEvents!=null && liveEvents.findFirstByMediaId(m.getMediaId()).isPresent())
                || (liveFireEvents!=null && liveFireEvents.findFirstByAnyLinkedMediaId(m.getMediaId()).isPresent());
        boolean linked=evidence!=null && evidence.countByMediaMediaId(m.getMediaId())>0;
        return eligible(m,now,live,linked);
    }

    static boolean eligible(Media m,LocalDateTime now,boolean liveEvent,boolean alertLinked) {
        // Both the stored expiry and the current policy must have passed: an edited timestamp cannot delete early.
        var policy = MediaRetentionPolicy.expiry(m);
        if (!"LOCAL_VPS".equals(m.getStorageProvider()) || !MediaRetentionPolicy.ROBOT_EVENT.equals(m.getMediaSource()) || m.isPinned() || !"AVAILABLE".equals(m.getUploadStatus())
                || m.getObjectKey() == null || m.getExpiresAt() == null || m.getExpiresAt().isAfter(now)
                || policy == null || policy.isAfter(now)) return false;
        if(alertLinked)return false;
        var event = m.getMissionEvent();
        if(event==null && m.getAlert()!=null)event=m.getAlert().getMissionEvent();
        if(event==null) {
            return liveEvent;
        }
        if (event.getMission() == null || !FINISHED.contains(event.getMission().getStatus())) return false;
        return event.getMissionStep() == null || STEP_DONE.contains(event.getMissionStep().getStatus());
    }

    /** Mission-only eligibility helper retained for focused policy tests. */
    static boolean eligible(Media m,LocalDateTime now) {
        var policy=MediaRetentionPolicy.expiry(m);
        if(!"LOCAL_VPS".equals(m.getStorageProvider())||!MediaRetentionPolicy.ROBOT_EVENT.equals(m.getMediaSource())||m.isPinned()
                ||!"AVAILABLE".equals(m.getUploadStatus())||m.getObjectKey()==null||m.getExpiresAt()==null||m.getExpiresAt().isAfter(now)
                ||policy==null||policy.isAfter(now))return false;
        var event=m.getMissionEvent();
        if(event==null||event.getMission()==null||!FINISHED.contains(event.getMission().getStatus()))return false;
        return event.getMissionStep()==null||STEP_DONE.contains(event.getMissionStep().getStatus());
    }
}
