package com.hsmibot.fire.live;

import com.hsmibot.media.service.DurableMediaUploadService;
import com.hsmibot.media.service.MediaUploadAdmission;
import com.hsmibot.media.service.UploadAttemptContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.List;

/** Persists fire evidence with the event and uploads through the fenced media path. */
@Service
public class FireMediaUploadQueue {
    private static final Logger log = LoggerFactory.getLogger(FireMediaUploadQueue.class);
    private final JdbcTemplate jdbc;
    private final MediaUploadAdmission admission;
    private final DurableMediaUploadService uploader;

    public FireMediaUploadQueue(JdbcTemplate jdbc, MediaUploadAdmission admission,
                                DurableMediaUploadService uploader) {
        this.jdbc = jdbc;
        this.admission = admission;
        this.uploader = uploader;
    }

    @Configuration(proxyBeanMethods = false)
    static class SchedulerConfiguration {
        @Bean
        ThreadPoolTaskScheduler fireMediaScheduler() {
            var scheduler = new ThreadPoolTaskScheduler();
            scheduler.setPoolSize(1);
            scheduler.setThreadNamePrefix("fire-media-");
            scheduler.setWaitForTasksToCompleteOnShutdown(true);
            scheduler.setAwaitTerminationSeconds(30);
            return scheduler;
        }
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void enqueue(long robotId, String eventKey, long mediaId, String type, byte[] bytes) {
        jdbc.update("""
                INSERT INTO fire_media_upload_queue
                    (media_id, robot_id, event_key, content_type, payload, available_at)
                VALUES (?, ?, ?, ?, ?, ?)
                """, mediaId, robotId, eventKey, type, bytes, now());
    }

    public boolean needsPayload(long mediaId) {
        return Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT EXISTS (SELECT 1 FROM media m
                    WHERE m.media_id = ? AND m.upload_status IN ('PENDING', 'FAILED', 'UPLOADING')
                      AND NOT EXISTS (SELECT 1 FROM fire_media_upload_queue q WHERE q.media_id = m.media_id))
                """, Boolean.class, mediaId));
    }

    @Scheduled(fixedDelayString = "${app.fire.media.poll-ms:500}", scheduler = "fireMediaScheduler")
    public void processDue() {
        var time = now();
        List<Long> due = jdbc.queryForList("""
                SELECT media_id FROM fire_media_upload_queue
                WHERE available_at <= ? AND (lease_until IS NULL OR lease_until < ?)
                ORDER BY available_at, media_id LIMIT 10
                """, Long.class, time, time);
        for (long mediaId : due) process(mediaId);
    }

    private void process(long mediaId) {
        var time = now();
        var lease = time.plusMinutes(5);
        int claimed = jdbc.update("""
                UPDATE fire_media_upload_queue SET lease_until = ?, attempts = attempts + 1
                WHERE media_id = ? AND available_at <= ? AND (lease_until IS NULL OR lease_until < ?)
                """, lease, mediaId, time, time);
        if (claimed != 1) return;
        var jobs = jdbc.query("""
                SELECT q.robot_id, q.event_key, q.content_type, q.payload, q.attempts,
                       m.file_name, m.upload_status
                FROM fire_media_upload_queue q JOIN media m ON m.media_id = q.media_id
                WHERE q.media_id = ?
                """, (rs, row) -> new Job(rs.getLong("robot_id"), rs.getString("event_key"),
                rs.getString("content_type"), rs.getBytes("payload"), rs.getInt("attempts"),
                rs.getString("file_name"), rs.getString("upload_status")), mediaId);
        if (jobs.isEmpty()) return;
        Job job = jobs.getFirst();
        long started = System.nanoTime();
        try {
            if (!"AVAILABLE".equals(job.status()) && !"DELETED".equals(job.status())) {
                var attempt = admission.admit(job.robotId(), mediaId);
                try {
                    uploader.upload(job.robotId(), UploadAttemptContext.from(attempt),
                            new LiveFireIngestService.PreparedMultipartFile(job.filename(), job.type(), job.bytes()));
                } finally {
                    admission.finishRequest(attempt);
                }
            }
            jdbc.update("DELETE FROM fire_media_upload_queue WHERE media_id = ? AND lease_until = ?", mediaId, lease);
            log.info("FIRE_MEDIA_COMPLETE eventKey={} mediaId={} elapsedMs={}", job.eventKey(), mediaId,
                    (System.nanoTime() - started) / 1_000_000);
        } catch (Exception failure) {
            String error = failure instanceof com.hsmibot.common.api.ApiException api
                    ? api.code() : failure.getClass().getSimpleName();
            long delaySeconds = Math.min(300, 5L * job.attempts());
            int updated = jdbc.update("""
                    UPDATE fire_media_upload_queue SET lease_until = NULL, available_at = ?, last_error = ?
                    WHERE media_id = ? AND lease_until = ?
                    """, now().plusSeconds(delaySeconds), error, mediaId, lease);
            if (updated == 1) {
                // Active upload ledger states belong to the existing media recovery service.
                jdbc.update("""
                        UPDATE media SET upload_status = 'FAILED', upload_error = ?
                        WHERE media_id = ? AND upload_status IN ('PENDING', 'FAILED')
                        """, error, mediaId);
            }
            log.warn("FIRE_MEDIA_DEFERRED eventKey={} mediaId={} attempt={} error={}",
                    job.eventKey(), mediaId, job.attempts(), error);
        }
    }

    private static LocalDateTime now() {
        return LocalDateTime.now(ZoneOffset.UTC).truncatedTo(ChronoUnit.MICROS);
    }

    private record Job(long robotId, String eventKey, String type, byte[] bytes, int attempts,
                       String filename, String status) {}
}
