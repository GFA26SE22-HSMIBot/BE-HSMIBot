package com.hsmibot.alert.service;

import com.hsmibot.alert.repository.AlertRetentionRepository;
import com.hsmibot.house.service.HouseAccess;
import com.hsmibot.media.service.MediaService;
import com.hsmibot.realtime.HouseRealtimePublisher;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Keeps at most N newest alerts per house (created_at DESC, alert_id DESC). Deletes older alerts and
 * then attempts storage cleanup for media that is no longer referenced. Disabled when
 * {@code ALERT_CLEANUP_ENABLED=false}. A single-thread scheduler plus an in-process guard prevent
 * overlapping runs; per-house house locks serialize with mission alert distributes.
 */
@Component
public class AlertRetentionCleanup {
    private static final Logger log = LoggerFactory.getLogger(AlertRetentionCleanup.class);

    public record Report(int housesProcessed, int alertsDeleted, int mediaDeleted, int mediaFailed,
                         boolean dryRun, long durationMs) {}

    private final AlertRetentionRepository retention;
    private final HouseAccess access;
    private final JdbcTemplate jdbc;
    private final MediaService mediaService;
    private final HouseRealtimePublisher realtime;
    private final TransactionTemplate write;
    private final TransactionTemplate read;
    private final boolean enabled;
    private final boolean dryRun;
    private final int maxCount;
    private final AtomicBoolean running = new AtomicBoolean(false);

    public AlertRetentionCleanup(AlertRetentionRepository retention, HouseAccess access, JdbcTemplate jdbc,
                                 MediaService mediaService, HouseRealtimePublisher realtime,
                                 PlatformTransactionManager manager,
                                 @Value("${app.alert.retention.enabled:true}") boolean enabled,
                                 @Value("${app.alert.retention.dry-run:false}") boolean dryRun,
                                 @Value("${app.alert.retention.max-count:20}") int maxCount) {
        if (maxCount < 1 || maxCount > 10_000)
            throw new IllegalStateException("app.alert.retention.max-count must be 1..10000");
        this.retention = retention;
        this.access = access;
        this.jdbc = jdbc;
        this.mediaService = mediaService;
        this.realtime = realtime;
        this.enabled = enabled;
        this.dryRun = dryRun;
        this.maxCount = maxCount;
        this.write = new TransactionTemplate(manager);
        this.read = new TransactionTemplate(manager);
        this.read.setReadOnly(true);
    }

    @Configuration(proxyBeanMethods = false)
    static class Scheduling {
        @Bean(name = "alertRetentionScheduler", defaultCandidate = false)
        ThreadPoolTaskScheduler alertRetentionScheduler() {
            var scheduler = new ThreadPoolTaskScheduler();
            scheduler.setPoolSize(1);
            scheduler.setThreadNamePrefix("alert-retention-");
            return scheduler;
        }
    }

    @Scheduled(
            fixedDelayString = "#{${app.alert.retention.interval-hours:5} * 3600000}",
            initialDelayString = "#{${app.alert.retention.initial-delay-ms:60000}}",
            scheduler = "alertRetentionScheduler")
    public void scheduled() {
        if (!enabled) return;
        run(dryRun);
    }

    /** Explicit entry for tests and ops; skips when another run is in progress. */
    public Report run(boolean dryRun) {
        if (!running.compareAndSet(false, true)) {
            log.warn("Alert retention skipped: previous run still in progress");
            return new Report(0, 0, 0, 0, dryRun, 0);
        }
        long started = System.currentTimeMillis();
        int houses = 0, deleted = 0, mediaDeleted = 0, mediaFailed = 0;
        try {
            if (!dryRun && TransactionSynchronizationManager.isActualTransactionActive())
                throw new IllegalStateException("Alert retention must not run inside an outer transaction");
            List<Long> houseIds = Objects.requireNonNullElse(
                    read.execute(s -> retention.findDistinctHouseIds()), List.of());
            for (Long houseId : houseIds) {
                HouseCleanupResult houseResult = dryRun
                        ? dryRunHouse(houseId)
                        : cleanupHouse(houseId);
                if (houseResult.considered()) {
                    houses++;
                    deleted += houseResult.alertsDeleted();
                    mediaDeleted += houseResult.mediaDeleted();
                    mediaFailed += houseResult.mediaFailed();
                }
            }
            long ms = System.currentTimeMillis() - started;
            log.info("Alert retention finished: houses={}, alertsDeleted={}, mediaDeleted={}, mediaFailed={}, durationMs={}{}",
                    houses, deleted, mediaDeleted, mediaFailed, ms,
                    dryRun ? " (dry run)" : "");
            return new Report(houses, deleted, mediaDeleted, mediaFailed, dryRun, ms);
        } catch (RuntimeException e) {
            log.error("Alert retention failed after {} ms: {}", System.currentTimeMillis() - started, e.toString(), e);
            throw e;
        } finally {
            running.set(false);
        }
    }

    private HouseCleanupResult dryRunHouse(Long houseId) {
        long count = Objects.requireNonNullElse(read.execute(s -> retention.countByHouseId(houseId)), 0L);
        if (count <= maxCount) return HouseCleanupResult.skipped();
        List<Long> excess = Objects.requireNonNullElse(
                read.execute(s -> retention.findExcessAlertIds(houseId, maxCount)), List.of());
        log.info("Alert retention dry-run house={}: would delete {} of {} alerts", houseId, excess.size(), count);
        return new HouseCleanupResult(true, excess.size(), 0, 0);
    }

    private HouseCleanupResult cleanupHouse(Long houseId) {
        HouseBatch batch = write.execute(status -> {
            access.lock(houseId);
            long count = retention.countByHouseId(houseId);
            if (count <= maxCount) return HouseBatch.empty();
            List<Long> excess = retention.findExcessAlertIds(houseId, maxCount);
            if (excess.isEmpty()) return HouseBatch.empty();
            Set<Long> mediaCandidates = collectMediaIds(excess);
            deleteAlertGraph(excess);
            Set<Long> orphans = filterUnreferencedMedia(mediaCandidates);
            return new HouseBatch(excess, orphans);
        });
        if (batch == null || batch.alertIds().isEmpty()) return HouseCleanupResult.skipped();

        int mediaOk = 0, mediaFail = 0;
        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
        for (Long mediaId : batch.orphanMediaIds()) {
            try {
                Boolean outcome = mediaService.deleteOrphanAfterAlertCleanup(mediaId, now);
                if (Boolean.TRUE.equals(outcome)) mediaOk++;
                else if (Boolean.FALSE.equals(outcome)) mediaFail++;
            } catch (RuntimeException e) {
                mediaFail++;
                log.warn("Alert retention media {} cleanup failed for house {}: {}", mediaId, houseId, e.toString());
                try {
                    write.executeWithoutResult(s -> jdbc.update(
                            "UPDATE media SET cleanup_attempted_at = ? WHERE media_id = ?", now, mediaId));
                } catch (RuntimeException ignored) {
                    // best-effort retry marker
                }
            }
        }
        realtime.alertsDeleted(houseId, batch.alertIds());
        log.info("Alert retention house={}: deletedAlerts={}, orphanMediaOk={}, orphanMediaFailed={}",
                houseId, batch.alertIds().size(), mediaOk, mediaFail);
        return new HouseCleanupResult(true, batch.alertIds().size(), mediaOk, mediaFail);
    }

    private Set<Long> collectMediaIds(Collection<Long> alertIds) {
        Set<Long> ids = new LinkedHashSet<>();
        if (alertIds.isEmpty()) return ids;
        String placeholders = placeholders(alertIds.size());
        Object[] args = alertIds.toArray();
        ids.addAll(jdbc.queryForList(
                "SELECT DISTINCT media_id FROM alert_evidence WHERE alert_id IN (" + placeholders + ")",
                Long.class, args));
        ids.addAll(jdbc.queryForList(
                "SELECT media_id FROM media WHERE alert_id IN (" + placeholders + ") AND upload_status <> 'DELETED'",
                Long.class, args));
        return ids;
    }

    private void deleteAlertGraph(List<Long> alertIds) {
        String placeholders = placeholders(alertIds.size());
        Object[] args = alertIds.toArray();
        if (tableExists("push_delivery")) {
            jdbc.update("""
                    DELETE FROM push_delivery
                    WHERE alert_recipient_id IN (
                        SELECT alert_recipient_id FROM alert_recipient WHERE alert_id IN (%s)
                    )
                    """.formatted(placeholders), args);
        }
        jdbc.update("DELETE FROM alert_recipient WHERE alert_id IN (" + placeholders + ")", args);
        nullAlertFk("live_recognition_event", placeholders, args);
        nullAlertFk("live_recognition_episode", placeholders, args);
        nullAlertFk("live_fire_event", placeholders, args);
        nullAlertFk("environment_episode", placeholders, args);
        nullAlertFk("safety_evaluation", placeholders, args);
        jdbc.update("UPDATE media SET alert_id = NULL WHERE alert_id IN (" + placeholders + ")", args);
        // alert_evidence cascades on alert delete; delete explicitly for H2 / clarity
        jdbc.update("DELETE FROM alert_evidence WHERE alert_id IN (" + placeholders + ")", args);
        int removed = jdbc.update("DELETE FROM alert WHERE alert_id IN (" + placeholders + ")", args);
        if (removed != alertIds.size())
            log.warn("Alert retention expected to delete {} alerts but removed {}", alertIds.size(), removed);
    }

    private void nullAlertFk(String table, String placeholders, Object[] args) {
        if (!tableExists(table)) return;
        jdbc.update("UPDATE " + table + " SET alert_id = NULL WHERE alert_id IN (" + placeholders + ")", args);
    }

    private Set<Long> filterUnreferencedMedia(Set<Long> candidates) {
        Set<Long> orphans = new LinkedHashSet<>();
        for (Long mediaId : candidates) {
            if (mediaId == null) continue;
            Integer evidence = jdbc.queryForObject(
                    "SELECT COUNT(*) FROM alert_evidence WHERE media_id = ?", Integer.class, mediaId);
            if (evidence != null && evidence > 0) continue;
            Integer alertLink = jdbc.queryForObject(
                    "SELECT COUNT(*) FROM media WHERE media_id = ? AND alert_id IS NOT NULL", Integer.class, mediaId);
            if (alertLink != null && alertLink > 0) continue;
            if (referencedByLiveMedia(mediaId)) continue;
            Integer deleted = jdbc.queryForObject(
                    "SELECT COUNT(*) FROM media WHERE media_id = ? AND upload_status = 'DELETED'", Integer.class, mediaId);
            if (deleted != null && deleted > 0) continue;
            orphans.add(mediaId);
        }
        return orphans;
    }

    private boolean referencedByLiveMedia(Long mediaId) {
        if (tableExists("live_recognition_event")) {
            Integer n = jdbc.queryForObject(
                    "SELECT COUNT(*) FROM live_recognition_event WHERE media_id = ?", Integer.class, mediaId);
            if (n != null && n > 0) return true;
        }
        if (tableExists("live_fire_event")) {
            Integer n = jdbc.queryForObject("""
                    SELECT COUNT(*) FROM live_fire_event
                    WHERE media_id = ? OR video_media_id = ? OR thumbnail_media_id = ?
                    """, Integer.class, mediaId, mediaId, mediaId);
            if (n != null && n > 0) return true;
        }
        return false;
    }

    private boolean tableExists(String table) {
        Integer n = jdbc.queryForObject("""
                SELECT COUNT(*) FROM information_schema.tables
                WHERE LOWER(table_name) = LOWER(?) AND table_schema IN (CURRENT_SCHEMA(), 'PUBLIC', 'public')
                """, Integer.class, table);
        return n != null && n > 0;
    }

    private static String placeholders(int n) {
        if (n < 1) throw new IllegalArgumentException("empty id list");
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < n; i++) {
            if (i > 0) sb.append(',');
            sb.append('?');
        }
        return sb.toString();
    }

    private record HouseBatch(List<Long> alertIds, Set<Long> orphanMediaIds) {
        static HouseBatch empty() { return new HouseBatch(List.of(), Set.of()); }
    }

    private record HouseCleanupResult(boolean considered, int alertsDeleted, int mediaDeleted, int mediaFailed) {
        static HouseCleanupResult skipped() { return new HouseCleanupResult(false, 0, 0, 0); }
    }
}
