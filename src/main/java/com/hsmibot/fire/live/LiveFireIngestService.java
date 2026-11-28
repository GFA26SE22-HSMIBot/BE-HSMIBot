package com.hsmibot.fire.live;

import com.hsmibot.alert.engine.AlertCategory;
import com.hsmibot.alert.engine.AlertEngineService;
import com.hsmibot.alert.engine.AlertObservation;
import com.hsmibot.alert.engine.AlertSourceType;
import com.hsmibot.alert.service.AlertDistributionService;
import com.hsmibot.face.service.PrivateFaceStorage;
import com.hsmibot.fire.live.dto.LiveFireDtos.EventView;
import com.hsmibot.fire.live.dto.LiveFireDtos.IngestResponse;
import com.hsmibot.fire.live.dto.LiveFireDtos.LifecycleUpdate;
import com.hsmibot.fire.live.dto.LiveFireDtos.TrackBatch;
import com.hsmibot.fire.live.dto.LiveFireDtos.TrackRelayResponse;
import com.hsmibot.fire.live.entity.LiveFireEvent;
import com.hsmibot.fire.live.repository.LiveFireEventRepository;
import com.hsmibot.house.service.HousePolicyService;
import com.hsmibot.realtime.HouseRealtimePublisher;
import com.hsmibot.robot.repository.RobotRepository;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.multipart.MultipartFile;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static com.hsmibot.house.service.HouseAccess.error;

@Service
public class LiveFireIngestService {
    private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(LiveFireIngestService.class);
    private final RobotRepository robots;
    private final LiveFireEventRepository events;
    private final PrivateFaceStorage storage;
    private final HouseRealtimePublisher realtime;
    private final AlertDistributionService alerts;
    private final HousePolicyService policies;
    private final Duration cooldown;
    private final boolean alertEnabled;
    private final TransactionTemplate alertTransaction;
    private final com.hsmibot.media.repository.MediaRepository mediaRepo;
    private final com.hsmibot.media.service.MediaStorage mediaStorage;
    private final com.hsmibot.media.service.MediaUploadAdmission mediaAdmission;
    private final com.hsmibot.media.service.DurableMediaUploadService durableMedia;
    private final com.hsmibot.media.service.MediaUploadService mediaUploads;
    private final com.hsmibot.environment.repository.EnvironmentEpisodeRepository environmentEpisodes;
    private final com.hsmibot.alert.repository.AlertEvidenceRepository alertEvidence;
    private final com.hsmibot.alert.repository.AlertRepository alertRepo;
    private final AlertEngineService alertEngine;
    private final org.springframework.beans.factory.ObjectProvider<com.hsmibot.mission.emergency.FireEmergencyPauseService> emergencyPause;
    /** How long an OPEN fire alert remains eligible to absorb new AI episodes from the same robot. */
    private final Duration incidentCorrelationWindow;

    @Autowired
    public LiveFireIngestService(RobotRepository robots, LiveFireEventRepository events, PrivateFaceStorage storage,
            HouseRealtimePublisher realtime, AlertDistributionService alerts, HousePolicyService policies,
            com.hsmibot.media.repository.MediaRepository mediaRepo,
            com.hsmibot.media.service.MediaStorage mediaStorage,
            com.hsmibot.media.service.MediaUploadAdmission mediaAdmission,
            com.hsmibot.media.service.DurableMediaUploadService durableMedia,
            com.hsmibot.media.service.MediaUploadService mediaUploads,
            PlatformTransactionManager transactionManager,
            @Autowired(required = false) com.hsmibot.environment.repository.EnvironmentEpisodeRepository environmentEpisodes,
            @Autowired(required = false) com.hsmibot.alert.repository.AlertEvidenceRepository alertEvidence,
            @Autowired(required = false) com.hsmibot.alert.repository.AlertRepository alertRepo,
            @Autowired(required = false) AlertEngineService alertEngine,
            org.springframework.beans.factory.ObjectProvider<com.hsmibot.mission.emergency.FireEmergencyPauseService> emergencyPause,
            @Value("${app.fire.live.alert-cooldown:PT120S}") Duration cooldown,
            @Value("${app.fire.live.incident-correlation-window:PT10M}") Duration incidentCorrelationWindow,
            @Value("${app.fire.live.alert-enabled:true}") boolean alertEnabled) {
        this.robots = robots;
        this.events = events;
        this.storage = storage;
        this.realtime = realtime;
        this.alerts = alerts;
        this.policies = policies;
        this.mediaRepo = mediaRepo;
        this.mediaStorage = mediaStorage;
        this.mediaAdmission = mediaAdmission;
        this.durableMedia = durableMedia;
        this.mediaUploads = mediaUploads;
        this.environmentEpisodes = environmentEpisodes;
        this.alertEvidence = alertEvidence;
        this.alertRepo = alertRepo;
        this.alertEngine = alertEngine;
        this.emergencyPause = emergencyPause;
        this.cooldown = cooldown == null || cooldown.isNegative() ? Duration.ofSeconds(120) : cooldown;
        this.incidentCorrelationWindow = incidentCorrelationWindow == null || incidentCorrelationWindow.isNegative()
                ? Duration.ofMinutes(10) : incidentCorrelationWindow;
        this.alertEnabled = alertEnabled;
        this.alertTransaction = new TransactionTemplate(transactionManager);
        this.alertTransaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    @Transactional(readOnly = true)
    public TrackRelayResponse relayTracks(Long robotId, TrackBatch batch) {
        var robot = robots.findById(robotId)
                .filter(r -> r.getHouse() != null)
                .orElseThrow(() -> error(404, "ROBOT_NOT_FOUND", "Không tìm thấy robot."));
        validateTrackBatch(batch);
        Long houseId = robot.getHouse().getHouseId();
        Map<String, Object> data = new LinkedHashMap<>();
        // Overlay is fire-only; drop any legacy smoke boxes from the AI worker.
        var fireTracks = batch.tracks().stream()
                .filter(t -> t.label() != null && "fire".equalsIgnoreCase(t.label()))
                .toList();
        data.put("capturedAt", batch.capturedAt().toString());
        data.put("frameId", batch.frameId());
        data.put("modelVersion", batch.modelVersion());
        data.put("latencyMs", batch.latencyMs());
        data.put("tracks", fireTracks);
        if (batch.lifecycle() != null) data.put("lifecycle", batch.lifecycle());
        if (batch.episodeId() != null) data.put("episodeId", batch.episodeId());
        if (batch.srcWidth() != null) data.put("srcWidth", batch.srcWidth());
        if (batch.srcHeight() != null) data.put("srcHeight", batch.srcHeight());
        if (batch.tensorWidth() != null) data.put("tensorWidth", batch.tensorWidth());
        if (batch.tensorHeight() != null) data.put("tensorHeight", batch.tensorHeight());
        if (batch.inputMode() != null) data.put("inputMode", batch.inputMode());
        boolean sensorHint = sensorHintActive(houseId, robotId);
        data.put("sensorHint", sensorHint);
        realtime.recognition(houseId, robotId, "fire.tracks", data);
        return new TrackRelayResponse(fireTracks.size(), Instant.now(), sensorHint);
    }

    private boolean sensorHintActive(Long houseId, Long robotId) {
        if (environmentEpisodes == null) return false;
        try {
            return environmentEpisodes.findByHouseHouseIdAndRobotRobotIdOrderByMetric(houseId, robotId).stream()
                    .anyMatch(ep -> com.hsmibot.environment.entity.EnvironmentEpisode.ACTIVE.equals(ep.getState())
                            && ("SMOKE".equalsIgnoreCase(ep.getMetric())
                            || "TEMPERATURE".equalsIgnoreCase(ep.getMetric())));
        } catch (RuntimeException ignored) {
            return false;
        }
    }

    private static void validateTrackBatch(TrackBatch batch) {
        if (batch == null) throw error(400, "INVALID_REQUEST", "Thiếu track batch.");
        Instant now = Instant.now();
        if (batch.capturedAt().isBefore(now.minusSeconds(30)) || batch.capturedAt().isAfter(now.plusSeconds(5))) {
            throw error(400, "TRACK_FRAME_STALE", "Frame realtime đã quá cũ hoặc nằm trong tương lai.");
        }
        for (var track : batch.tracks()) {
            var b = track.bbox();
            if (b.stream().anyMatch(v -> v == null || !Double.isFinite(v) || v < 0 || v > 1)
                    || b.get(0) >= b.get(2) || b.get(1) >= b.get(3)) {
                throw error(400, "TRACK_BBOX_INVALID", "Bounding box phải là [x1,y1,x2,y2] chuẩn hóa 0..1.");
            }
        }
    }

    public IngestResponse ingest(Long robotId, String eventKey, String label, Double confidence,
            String bboxJson, String detectionsJson, String modelVersion, Integer latencyMs, Instant capturedAt,
            MultipartFile evidence) {
        return ingest(robotId, eventKey, label, confidence, bboxJson, detectionsJson, modelVersion, latencyMs,
                capturedAt, null, null, null, null, null, null, null, null, null, evidence, null);
    }

    public IngestResponse ingest(Long robotId, String eventKey, String label, Double confidence,
            String bboxJson, String detectionsJson, String modelVersion, Integer latencyMs, Instant capturedAt,
            Instant detectedAt, String frameId, String episodeId, String lifecycle,
            Integer srcWidth, Integer srcHeight, Integer tensorWidth, Integer tensorHeight, String inputMode,
            MultipartFile evidence, MultipartFile thumbnail) {
        if (eventKey == null || eventKey.isBlank() || eventKey.length() > 128) {
            throw error(400, "INVALID_REQUEST", "eventKey không hợp lệ.");
        }
        if (label == null || label.isBlank() || label.length() > 32) {
            throw error(400, "INVALID_REQUEST", "label không hợp lệ.");
        }
        // Vision live-fire is fire-only (camera smoke class is not accepted).
        if (!"fire".equalsIgnoreCase(label.trim())) {
            throw error(400, "INVALID_REQUEST", "Live fire chỉ nhận label fire.");
        }
        if (confidence == null || !Double.isFinite(confidence) || confidence < 0 || confidence > 1) {
            throw error(400, "INVALID_REQUEST", "confidence phải nằm trong khoảng 0..1.");
        }
        var existing = events.findByEventKey(eventKey.trim());
        if (existing.isPresent()) {
            var e = existing.get();
            if (e.getMediaId() != null && evidence != null && !evidence.isEmpty()) {
                retryDurableMedia(robotId, e.getMediaId(), evidence);
            }
            if (e.getAlertId() == null) resumeFireAlert(robotId, e);
            return new IngestResponse(e.getLiveFireEventId(), true, e.getLabel(), e.getAlertId(), e.getLifecycle());
        }
        var robot = robots.findById(robotId)
                .filter(r -> r.getHouse() != null)
                .orElseThrow(() -> error(404, "ROBOT_NOT_FOUND", "Không tìm thấy robot."));
        Long houseId = robot.getHouse().getHouseId();
        Instant when = capturedAt == null ? Instant.now() : capturedAt;

        String evidenceType = null;
        Long evidenceSize = null;
        Long mediaId = null;
        byte[] evidenceBytes = null;
        String mediaType = "IMAGE";
        Integer durationSec = null;
        if (evidence != null && !evidence.isEmpty()) {
            PreparedFireEvidence prepared = prepareFireEvidence(evidence);
            evidenceBytes = prepared.bytes();
            evidenceType = prepared.contentType();
            evidenceSize = (long) evidenceBytes.length;
            mediaType = prepared.mediaType();
            durationSec = prepared.durationSec();
            if (mediaStorage != null && mediaRepo != null && mediaAdmission != null && durableMedia != null) {
                var m = new com.hsmibot.media.entity.Media();
                m.setMediaType(mediaType);
                m.setFileName(evidence.getOriginalFilename() != null && !evidence.getOriginalFilename().isBlank()
                        ? evidence.getOriginalFilename()
                        : ("VIDEO".equals(mediaType) ? "evidence.mp4" : "evidence.jpg"));
                m.setMimeType(evidenceType);
                m.setFileSize(evidenceSize);
                m.setDuration(durationSec);
                m.setUploadStatus("PENDING");
                m.setUploadAttempt(0);
                m.setCreatedAt(LocalDateTime.now(ZoneOffset.UTC));
                m.setCapturedAt(LocalDateTime.ofInstant(when, ZoneOffset.UTC));
                m.setMediaSource(com.hsmibot.media.service.MediaRetentionPolicy.ROBOT_EVENT);
                m.setRetentionClass("FIRE");
                mediaId = mediaRepo.saveAndFlush(m).getMediaId();
            }
        }

        Long thumbnailMediaId = null;
        byte[] thumbnailBytes = null;
        String thumbnailType = null;
        if (thumbnail != null && !thumbnail.isEmpty() && mediaStorage != null && mediaRepo != null
                && mediaAdmission != null && durableMedia != null) {
            try {
                var prepared = storage.prepare(thumbnail);
                thumbnailBytes = prepared.bytes();
                thumbnailType = prepared.contentType();
                var tm = new com.hsmibot.media.entity.Media();
                tm.setMediaType("IMAGE");
                tm.setFileName("thumbnail.jpg");
                tm.setMimeType(thumbnailType);
                tm.setFileSize((long) thumbnailBytes.length);
                tm.setUploadStatus("PENDING");
                tm.setUploadAttempt(0);
                tm.setCreatedAt(LocalDateTime.now(ZoneOffset.UTC));
                tm.setCapturedAt(LocalDateTime.ofInstant(when, ZoneOffset.UTC));
                tm.setMediaSource(com.hsmibot.media.service.MediaRetentionPolicy.ROBOT_EVENT);
                tm.setRetentionClass("FIRE");
                thumbnailMediaId = mediaRepo.saveAndFlush(tm).getMediaId();
            } catch (RuntimeException thumbErr) {
                log.warn("Live fire thumbnail prepare failed: {}", thumbErr.toString());
                thumbnailMediaId = null;
                thumbnailBytes = null;
            }
        }

        String resolvedLifecycle = (lifecycle == null || lifecycle.isBlank()) ? "CONFIRMED" : lifecycle.trim();
        var event = new LiveFireEvent();
        event.setHouseId(houseId);
        event.setRobotId(robotId);
        event.setEventKey(eventKey.trim());
        event.setLabel(label.trim());
        event.setConfidence(confidence);
        event.setBboxJson(bboxJson);
        event.setDetectionsJson(detectionsJson);
        event.setEvidenceContentType(evidenceType);
        event.setEvidenceSizeBytes(evidenceSize);
        event.setMediaId(mediaId);
        event.setThumbnailMediaId(thumbnailMediaId);
        event.setModelVersion(modelVersion);
        event.setLatencyMs(latencyMs);
        event.setCapturedAt(when);
        event.setDetectedAt(detectedAt != null ? detectedAt : when);
        event.setCreatedAt(Instant.now());
        event.setEpisodeId(episodeId);
        event.setLifecycle(resolvedLifecycle);
        event.setFrameId(frameId);
        event.setSrcWidth(srcWidth);
        event.setSrcHeight(srcHeight);
        event.setTensorWidth(tensorWidth);
        event.setTensorHeight(tensorHeight);
        event.setInputMode(inputMode);
        try {
            events.saveAndFlush(event);
        } catch (org.springframework.dao.DataIntegrityViolationException duplicate) {
            if (mediaId != null) mediaRepo.deleteById(mediaId);
            if (thumbnailMediaId != null) mediaRepo.deleteById(thumbnailMediaId);
            var winner = events.findByEventKey(eventKey.trim()).orElseThrow(() -> duplicate);
            if (winner.getMediaId() != null && evidence != null && !evidence.isEmpty()) {
                retryDurableMedia(robotId, winner.getMediaId(), evidence);
            }
            if (winner.getAlertId() == null) resumeFireAlert(robotId, winner);
            return new IngestResponse(winner.getLiveFireEventId(), true, winner.getLabel(), winner.getAlertId(),
                    winner.getLifecycle());
        }

        // Alert-first: event + PENDING media are durable before STOMP; upload must not gate the alert.
        // EpisodeId is an AI observation span — Backend correlates into one OPEN fire incident when possible.
        Long alertId = null;
        if (alertEnabled) {
            final Long evidenceMediaId = mediaId;
            Instant observedAt = event.getCapturedAt() != null ? event.getCapturedAt()
                    : (event.getDetectedAt() != null ? event.getDetectedAt() : Instant.now());
            String notifyCooldownKey = fireIncidentNotifyKey(robotId);
            try {
                // Prefer absorbing into an existing OPEN/ACKNOWLEDGED fire incident for this robot
                // even when AI minted a new episodeId (bbox drift / look-away / look-back).
                Long correlated = alertTransaction.execute(tx -> correlateIntoOpenFire(
                        robot.getHouse().getHouseId(), robotId, evidenceMediaId, observedAt));
                if (correlated != null) {
                    alertId = correlated;
                    event.setAlertId(alertId);
                    events.save(event);
                    log.info("FIRE_INCIDENT_CORRELATED alertId={} robotId={} episodeId={} eventKey={} reason=open_fire_same_robot",
                            alertId, robotId, episodeId, eventKey.trim());
                } else if (alertEngine != null && alertEngine.enabled()) {
                    var result = alertTransaction.execute(tx -> alertEngine.accept(new AlertObservation(
                            AlertCategory.FIRE_SAFETY,
                            AlertSourceType.AI_FIRE,
                            robotId,
                            robot.getHouse().getHouseId(),
                            "live-fire-event:" + robotId + ":" + eventKey.trim(),
                            observedAt,
                            "FIRE_DETECTED",
                            "Phát hiện dấu hiệu cháy",
                            "Camera robot phát hiện dấu hiệu cháy trên hình ảnh.",
                            event.getConfidence(),
                            null, null, null,
                            evidenceMediaId != null ? List.of(evidenceMediaId) : List.of(),
                            notifyCooldownKey,
                            Instant.now().plus(cooldown),
                            null)));
                    if (result != null && result.alertId() != null) {
                        alertId = result.alertId();
                        event.setAlertId(alertId);
                        events.save(event);
                        log.info("FIRE_INCIDENT_CREATED alertId={} robotId={} episodeId={} eventKey={} severity={}",
                                alertId, robotId, episodeId, eventKey.trim(), result.severity());
                    }
                } else {
                    var dispatch = alertTransaction.execute(tx -> alerts.distributeEnvironmentAlert(robot, "FIRE_DETECTED",
                            "HIGH", "Phát hiện dấu hiệu cháy",
                            "Camera robot phát hiện dấu hiệu cháy trên hình ảnh.",
                            "live-fire-event:" + robotId + ":" + eventKey.trim(),
                            notifyCooldownKey,
                            LocalDateTime.ofInstant(Instant.now().plus(cooldown), ZoneOffset.UTC),
                            evidenceMediaId != null ? List.of(evidenceMediaId) : List.of()));
                    if (dispatch != null) {
                        alertId = dispatch.alertId();
                        event.setAlertId(alertId);
                        events.save(event);
                        log.info("FIRE_INCIDENT_CREATED alertId={} robotId={} episodeId={} eventKey={} dedup={} cooldownSuppressed={}",
                                alertId, robotId, episodeId, eventKey.trim(),
                                dispatch.deduplicated(), dispatch.cooldownSuppressed());
                    }
                }
            } catch (RuntimeException ex) {
                log.warn("FIRE_INCIDENT_DISPATCH_FAILED robotId={} eventKey={}: {}",
                        robotId, eventKey, ex.toString());
            }
            // Emergency pause after alert id is known; never wait for evidence upload.
            triggerEmergencyPause(robotId, houseId, alertId);
        }

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("eventId", event.getLiveFireEventId());
        data.put("eventKey", event.getEventKey());
        data.put("label", event.getLabel());
        data.put("confidence", event.getConfidence());
        data.put("modelVersion", event.getModelVersion() == null ? "" : event.getModelVersion());
        data.put("latencyMs", event.getLatencyMs());
        data.put("hasEvidence", mediaId != null);
        data.put("evidencePending", mediaId != null);
        data.put("mediaId", mediaId);
        data.put("thumbnailMediaId", thumbnailMediaId);
        data.put("capturedAt", event.getCapturedAt().toString());
        data.put("detectedAt", event.getDetectedAt() == null ? null : event.getDetectedAt().toString());
        data.put("frameId", event.getFrameId());
        data.put("episodeId", event.getEpisodeId());
        data.put("lifecycle", event.getLifecycle());
        data.put("alertId", alertId);
        realtime.recognition(houseId, robotId, "fire.updated", data);

        if (mediaId != null && evidenceBytes != null) {
            if (mediaAdmission == null || durableMedia == null) {
                throw new IllegalStateException("Durable Media ingestion is not configured");
            }
            String filename = evidence.getOriginalFilename() != null && !evidence.getOriginalFilename().isBlank()
                    ? evidence.getOriginalFilename()
                    : ("VIDEO".equals(mediaType) ? "evidence.mp4" : "evidence.jpg");
            try {
                uploadDurably(robotId, mediaId, filename, evidenceType, evidenceBytes);
            } catch (RuntimeException uploadErr) {
                log.warn("Live fire evidence upload deferred (mediaId={}): {}", mediaId, uploadErr.toString());
            }
        }
        if (thumbnailMediaId != null && thumbnailBytes != null && thumbnailType != null) {
            try {
                uploadDurably(robotId, thumbnailMediaId, "thumbnail.jpg", thumbnailType, thumbnailBytes);
            } catch (RuntimeException thumbErr) {
                log.warn("Live fire thumbnail upload deferred (mediaId={}): {}", thumbnailMediaId, thumbErr.toString());
            }
        }

        return new IngestResponse(event.getLiveFireEventId(), false, event.getLabel(), alertId, resolvedLifecycle);
    }

    public void updateLifecycle(Long robotId, LifecycleUpdate update) {
        var robot = robots.findById(robotId)
                .filter(r -> r.getHouse() != null)
                .orElseThrow(() -> error(404, "ROBOT_NOT_FOUND", "Không tìm thấy robot."));
        Long houseId = robot.getHouse().getHouseId();
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("episodeId", update.episodeId());
        data.put("lifecycle", update.lifecycle());
        data.put("label", update.label());
        data.put("confidence", update.confidence());
        // RESOLVED from AI means camera observation ended — not that the fire was extinguished.
        if (update.lifecycle() != null && "RESOLVED".equalsIgnoreCase(update.lifecycle().trim())) {
            data.put("observationEnded", true);
        }
        realtime.recognition(houseId, robotId, "fire.lifecycle", data);
    }

    /**
     * Attach async MP4 clip to an existing live-fire event/alert after JPEG-first ingest.
     * Does not create a new alert or replace the JPEG evidence mediaId.
     * Must NOT run inside a Spring transaction: MediaUploadAdmission refuses nested txns.
     */
    public IngestResponse attachVideo(Long robotId, String eventKey, Long eventId, MultipartFile evidence) {
        if (evidence == null || evidence.isEmpty()) {
            throw error(400, "INVALID_EVIDENCE", "Thiếu video bằng chứng.");
        }
        LiveFireEvent event = null;
        if (eventId != null) {
            event = events.findById(eventId).orElse(null);
        }
        if (event == null && eventKey != null && !eventKey.isBlank()) {
            event = events.findByEventKey(eventKey.trim()).orElse(null);
        }
        if (event == null || !robotId.equals(event.getRobotId())) {
            throw error(404, "LIVE_FIRE_NOT_FOUND", "Không tìm thấy sự kiện phát hiện cháy.");
        }
        PreparedFireEvidence prepared = prepareFireEvidence(evidence);
        if (!"VIDEO".equals(prepared.mediaType())) {
            throw error(415, "UNSUPPORTED_MEDIA_TYPE", "Chỉ chấp nhận video/mp4 cho attach async.");
        }
        Long videoMediaId = null;
        if (mediaRepo != null && mediaStorage != null && mediaAdmission != null && durableMedia != null) {
            var m = new com.hsmibot.media.entity.Media();
            m.setMediaType("VIDEO");
            m.setFileName(evidence.getOriginalFilename() != null && !evidence.getOriginalFilename().isBlank()
                    ? evidence.getOriginalFilename() : "evidence.mp4");
            m.setMimeType(prepared.contentType());
            m.setFileSize((long) prepared.bytes().length);
            m.setDuration(prepared.durationSec());
            m.setCapturedAt(event.getCapturedAt() == null ? LocalDateTime.now(ZoneOffset.UTC)
                    : LocalDateTime.ofInstant(event.getCapturedAt(), ZoneOffset.UTC));
            m.setUploadStatus("PENDING");
            m.setUploadAttempt(0);
            m.setCreatedAt(LocalDateTime.now(ZoneOffset.UTC));
            m.setMediaSource(com.hsmibot.media.service.MediaRetentionPolicy.ROBOT_EVENT);
            m.setRetentionClass("FIRE");
            videoMediaId = mediaRepo.saveAndFlush(m).getMediaId();
            final Long attachedVideoId = videoMediaId;
            // Ownership for admit() resolves via live_fire_event.video_media_id before bytes land.
            event.setVideoMediaId(attachedVideoId);
            events.saveAndFlush(event);
            if (event.getAlertId() != null && alertEvidence != null && alertRepo != null) {
                alertRepo.findById(event.getAlertId()).ifPresent(alert -> {
                    if (alertEvidence.findByAlertAlertIdAndMediaMediaId(alert.getAlertId(), attachedVideoId).isEmpty()) {
                        var link = new com.hsmibot.alert.entity.AlertEvidence();
                        link.setAlert(alert);
                        link.setMedia(mediaRepo.findById(attachedVideoId).orElseThrow());
                        link.setEvidenceRole("VIDEO");
                        int order = alertEvidence.findByAlertAlertIdOrderBySortOrderAsc(alert.getAlertId()).size();
                        link.setSortOrder(order);
                        link.setCreatedAt(LocalDateTime.now(ZoneOffset.UTC));
                        alertEvidence.save(link);
                    }
                });
            }
            try {
                uploadDurably(robotId, attachedVideoId, m.getFileName(), prepared.contentType(), prepared.bytes());
            } catch (RuntimeException uploadErr) {
                log.warn("Live fire async video upload failed: {}", uploadErr.toString());
                event.setVideoMediaId(null);
                events.saveAndFlush(event);
                mediaRepo.deleteById(attachedVideoId);
                throw uploadErr;
            }
        }
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("eventId", event.getLiveFireEventId());
        data.put("eventKey", event.getEventKey());
        data.put("videoMediaId", videoMediaId);
        data.put("alertId", event.getAlertId());
        data.put("episodeId", event.getEpisodeId());
        var robot = robots.findById(robotId).filter(r -> r.getHouse() != null).orElse(null);
        if (robot != null) {
            realtime.recognition(robot.getHouse().getHouseId(), robotId, "fire.updated", data);
        }
        return new IngestResponse(event.getLiveFireEventId(), true, event.getLabel(), event.getAlertId(),
                event.getLifecycle());
    }

    private record PreparedFireEvidence(byte[] bytes, String contentType, String mediaType, Integer durationSec) {}

    /** Accept JPEG/PNG stills via PrivateFaceStorage, or video/mp4 clip bytes for fire evidence. */
    private PreparedFireEvidence prepareFireEvidence(MultipartFile evidence) {
        String declared = evidence.getContentType() == null ? "" : evidence.getContentType().toLowerCase(java.util.Locale.ROOT).trim();
        String name = evidence.getOriginalFilename() == null ? "" : evidence.getOriginalFilename().toLowerCase(java.util.Locale.ROOT);
        boolean video = declared.startsWith("video/") || name.endsWith(".mp4") || name.endsWith(".webm") || name.endsWith(".mov");
        if (video) {
            try {
                long max = 26_214_400L;
                if (evidence.getSize() > max) {
                    throw error(413, "FILE_TOO_LARGE", "Video bằng chứng cháy tối đa 26MB.");
                }
                byte[] bytes;
                try (var in = evidence.getInputStream()) {
                    bytes = in.readNBytes((int) max + 1);
                }
                if (bytes.length > max) {
                    throw error(413, "FILE_TOO_LARGE", "Video bằng chứng cháy quá lớn.");
                }
                String type = declared.startsWith("video/") ? declared : "video/mp4";
                if (!java.util.Set.of("video/mp4", "video/webm", "video/quicktime").contains(type)) {
                    type = "video/mp4";
                }
                return new PreparedFireEvidence(bytes, type, "VIDEO", 10);
            } catch (java.io.IOException io) {
                throw error(400, "INVALID_EVIDENCE", "Không đọc được video bằng chứng cháy.");
            }
        }
        PrivateFaceStorage.Prepared prepared = storage.prepare(evidence);
        return new PreparedFireEvidence(prepared.bytes(), prepared.contentType(), "IMAGE", null);
    }

    private void retryDurableMedia(long robotId, long mediaId, MultipartFile evidence) {
        if (mediaAdmission == null || durableMedia == null) return;
        var prepared = prepareFireEvidence(evidence);
        String filename = evidence.getOriginalFilename() != null && !evidence.getOriginalFilename().isBlank()
                ? evidence.getOriginalFilename()
                : ("VIDEO".equals(prepared.mediaType()) ? "evidence.mp4" : "evidence.jpg");
        uploadDurably(robotId, mediaId, filename, prepared.contentType(), prepared.bytes());
    }

    private void uploadDurably(long robotId, long mediaId, String filename, String type, byte[] bytes) {
        var attempt = mediaAdmission.admit(robotId, mediaId);
        try {
            durableMedia.upload(robotId, com.hsmibot.media.service.UploadAttemptContext.from(attempt),
                    new PreparedMultipartFile(filename, type, bytes));
        } finally {
            try {
                mediaAdmission.finishRequest(attempt);
            } catch (java.io.IOException | RuntimeException cleanup) {
                log.error("Could not finish Live Fire Media admission for operation {}", attempt.operationId(), cleanup);
            }
        }
    }

    /**
     * Notification cooldown key for fire incidents.
     * Intentionally NOT episode-scoped: AI may mint a new episodeId when the bbox drifts or the
     * robot looks away/back, but those observations still belong to one OPEN fire incident.
     * Independent fires after RESOLVED still create a new alert (correlation only sees OPEN/ACK).
     */
    static String fireIncidentNotifyKey(long robotId) {
        return "live-fire:" + robotId + ":fire-incident";
    }

    /** @deprecated use {@link #fireIncidentNotifyKey(long)} — kept for test/compat naming. */
    static String fireCooldownKey(long robotId, String episodeId, String eventKey) {
        return fireIncidentNotifyKey(robotId);
    }

    /**
     * Absorb a new AI fire observation into an existing OPEN/ACKNOWLEDGED fire alert for this robot.
     * Returns the correlated alert id, or null when a new incident should be created.
     */
    private Long correlateIntoOpenFire(Long houseId, long robotId, Long evidenceMediaId, Instant observedAt) {
        if (alertRepo == null || houseId == null) return null;
        LocalDateTime since = LocalDateTime.ofInstant(
                Instant.now().minus(incidentCorrelationWindow), ZoneOffset.UTC);
        var open = alertRepo.findOpenFireForRobot(houseId, Long.toString(robotId), since);
        if (open == null || open.isEmpty()) return null;
        var target = open.getFirst();
        if (evidenceMediaId != null) {
            alerts.linkEvidenceToAlert(target.getAlertId(), List.of(evidenceMediaId));
        }
        // Touch cooldown window so subsequent episode-scoped leftovers still suppress spam creates.
        target.setCooldownKey(fireIncidentNotifyKey(robotId));
        target.setCooldownUntil(LocalDateTime.ofInstant(Instant.now().plus(cooldown), ZoneOffset.UTC));
        if (target.getMessage() == null || target.getMessage().isBlank()) {
            target.setMessage("Camera robot phát hiện dấu hiệu cháy trên hình ảnh.");
        }
        alertRepo.save(target);
        return target.getAlertId();
    }

    private void resumeFireAlert(long robotId, LiveFireEvent event) {
        if (!alertEnabled) return;
        var robot = robots.findById(robotId).filter(r -> r.getHouse() != null).orElse(null);
        // Alert-first: do not gate resume on Media AVAILABLE.
        if (robot == null) return;
        // Skip legacy camera-smoke rows; vision alerts are fire-only.
        if (event.getLabel() != null && !"fire".equalsIgnoreCase(event.getLabel())) return;
        String alertType = "FIRE_DETECTED";
        String title = "Phát hiện dấu hiệu cháy";
        String body = "Camera robot phát hiện dấu hiệu cháy trên hình ảnh.";
        String severity = "HIGH";
        String dedupe = "live-fire-event:" + robotId + ":" + event.getEventKey();
        String cooldownKey = fireIncidentNotifyKey(robotId);
        try {
            Instant observedAt = event.getCapturedAt() != null ? event.getCapturedAt() : Instant.now();
            Long correlated = alertTransaction.execute(tx -> correlateIntoOpenFire(
                    robot.getHouse().getHouseId(), robotId, event.getMediaId(), observedAt));
            if (correlated != null) {
                event.setAlertId(correlated);
                events.save(event);
                triggerEmergencyPause(robotId, robot.getHouse().getHouseId(), correlated);
                return;
            }
            if (alertEngine != null && alertEngine.enabled()) {
                var result = alertTransaction.execute(tx -> alertEngine.accept(new AlertObservation(
                        AlertCategory.FIRE_SAFETY, AlertSourceType.AI_FIRE, robotId, robot.getHouse().getHouseId(),
                        dedupe, observedAt, alertType, title, body, event.getConfidence(),
                        null, null, null,
                        event.getMediaId() != null ? List.of(event.getMediaId()) : List.of(),
                        cooldownKey, Instant.now().plus(cooldown), null)));
                if (result != null && result.alertId() != null) {
                    event.setAlertId(result.alertId());
                    events.save(event);
                    triggerEmergencyPause(robotId, robot.getHouse().getHouseId(), result.alertId());
                }
                return;
            }
            var dispatch = alertTransaction.execute(tx -> alerts.distributeEnvironmentAlert(robot, alertType,
                    severity, title, body,
                    dedupe, cooldownKey, LocalDateTime.now(ZoneOffset.UTC).plus(cooldown),
                    event.getMediaId() == null ? List.of() : List.of(event.getMediaId())));
            if (dispatch != null) {
                event.setAlertId(dispatch.alertId());
                events.save(event);
                triggerEmergencyPause(robotId, robot.getHouse().getHouseId(), dispatch.alertId());
            }
        } catch (RuntimeException ignored) {
            /* retrying the same event retries alert delivery */
        }
    }

    private void triggerEmergencyPause(long robotId, long houseId, Long alertId) {
        if (alertId == null) return;
        try {
            var pause = emergencyPause.getIfAvailable();
            if (pause != null) pause.onFireAlert(robotId, houseId, alertId);
        } catch (RuntimeException ex) {
            log.warn("FIRE_EMERGENCY_PAUSE_HOOK_FAILED robotId={} alertId={}: {}", robotId, alertId, ex.toString());
        }
    }

    private record PreparedMultipartFile(String originalFilename, String contentType, byte[] bytes) implements MultipartFile {
        public String getName() { return "file"; }
        public String getOriginalFilename() { return originalFilename; }
        public String getContentType() { return contentType; }
        public boolean isEmpty() { return bytes == null || bytes.length == 0; }
        public long getSize() { return bytes == null ? 0 : bytes.length; }
        public byte[] getBytes() { return bytes.clone(); }
        public java.io.InputStream getInputStream() { return new java.io.ByteArrayInputStream(bytes); }
        public void transferTo(java.io.File dest) throws java.io.IOException { java.nio.file.Files.write(dest.toPath(), bytes); }
        public void transferTo(java.nio.file.Path dest) throws java.io.IOException { java.nio.file.Files.write(dest, bytes); }
    }

    @Transactional(readOnly = true)
    public List<EventView> list(Long accountId, Long houseId, int limit) {
        policies.require(accountId, houseId, HousePolicyService.Permission.HISTORY);
        int size = Math.min(Math.max(limit, 1), 50);
        return events.findByHouseIdOrderByCreatedAtDesc(houseId, PageRequest.of(0, size))
                .stream().map(EventView::of).toList();
    }

    public byte[] evidence(Long accountId, Long houseId, Long eventId) {
        policies.require(accountId, houseId, HousePolicyService.Permission.HISTORY);
        var event = events.findByLiveFireEventIdAndHouseId(eventId, houseId)
                .orElseThrow(() -> error(404, "LIVE_FIRE_NOT_FOUND", "Không tìm thấy sự kiện phát hiện cháy."));
        if (event.getMediaId() != null && mediaUploads != null) {
            var download = mediaUploads.download(accountId, event.getMediaId());
            if (download == null || download.stream() == null) {
                throw error(404, "EVIDENCE_NOT_FOUND", "Media evidence is not ready.");
            }
            try (var stream = download.stream()) {
                return stream.readNBytes(25 * 1024 * 1024 + 1);
            } catch (java.io.IOException io) {
                throw error(503, "EVIDENCE_UNAVAILABLE", "Evidence could not be read.");
            }
        }
        throw error(404, "EVIDENCE_NOT_FOUND", "Sự kiện không có ảnh chứng cứ.");
    }

    @Transactional(readOnly = true)
    public String evidenceContentType(Long accountId, Long houseId, Long eventId) {
        policies.require(accountId, houseId, HousePolicyService.Permission.HISTORY);
        return events.findByLiveFireEventIdAndHouseId(eventId, houseId)
                .map(e -> e.getMediaId() != null && mediaRepo != null
                        ? mediaRepo.findById(e.getMediaId()).map(com.hsmibot.media.entity.Media::getMimeType)
                                .orElse(e.getEvidenceContentType())
                        : e.getEvidenceContentType())
                .orElse("image/jpeg");
    }
}