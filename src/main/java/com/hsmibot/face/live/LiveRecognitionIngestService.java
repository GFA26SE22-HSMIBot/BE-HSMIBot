package com.hsmibot.face.live;

import com.hsmibot.alert.service.AlertDistributionService;
import com.hsmibot.face.live.dto.LiveRecognitionDtos.EventView;
import com.hsmibot.face.live.dto.LiveRecognitionDtos.GalleryWorkerEntry;
import com.hsmibot.face.live.dto.LiveRecognitionDtos.GalleryWorkerResponse;
import com.hsmibot.face.live.dto.LiveRecognitionDtos.IngestResponse;
import com.hsmibot.face.live.dto.LiveRecognitionDtos.TrackBatch;
import com.hsmibot.face.live.dto.LiveRecognitionDtos.TrackRelayResponse;
import com.hsmibot.face.live.dto.LiveRecognitionDtos.PresenceBatch;
import com.hsmibot.face.live.entity.LiveRecognitionEvent;
import com.hsmibot.face.live.repository.LiveRecognitionEventRepository;
import com.hsmibot.face.live.repository.LiveRecognitionEpisodeRepository;
import com.hsmibot.face.live.entity.LiveRecognitionEpisode;
import com.hsmibot.face.recognition.FaceAiClient;
import com.hsmibot.face.service.PrivateFaceStorage;
import com.hsmibot.house.service.HousePolicyService;
import com.hsmibot.realtime.HouseRealtimePublisher;
import com.hsmibot.robot.repository.RobotRepository;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.web.multipart.MultipartFile;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.*;
import static com.hsmibot.house.service.HouseAccess.error;

/**
 * Worker gallery + recognition ingest for continuous MJPEG recognition.
 * FACE-04 Mission evidence analysis remains a separate path.
 */
@Service
public class LiveRecognitionIngestService {
    private final RobotRepository robots;
    private final LiveGalleryService gallery;
    private final LiveRecognitionEventRepository events;
    private final LiveRecognitionEpisodeRepository episodes;
    private final PrivateFaceStorage storage;
    private final HouseRealtimePublisher realtime;
    private final AlertDistributionService alerts;
    private final HousePolicyService policies;
    private final Duration cooldown;
    private final boolean alertOnUnknown;
    private final Duration episodeAbsence;
    private final TransactionTemplate alertTransaction;
    private final com.hsmibot.media.repository.MediaRepository mediaRepo;
    private final com.hsmibot.media.service.MediaStorage mediaStorage;

    @org.springframework.beans.factory.annotation.Autowired
    public LiveRecognitionIngestService(RobotRepository robots, LiveGalleryService gallery,
            LiveRecognitionEventRepository events, LiveRecognitionEpisodeRepository episodes, PrivateFaceStorage storage,
            HouseRealtimePublisher realtime, AlertDistributionService alerts, HousePolicyService policies,
            com.hsmibot.media.repository.MediaRepository mediaRepo,
            com.hsmibot.media.service.MediaStorage mediaStorage,
            PlatformTransactionManager transactionManager,
            @Value("${app.face.live.alert-cooldown:PT60S}") Duration cooldown,
            @Value("${app.face.live.alert-on-unknown:true}") boolean alertOnUnknown,
            @Value("${app.face.live.episode-absence:PT30S}") Duration episodeAbsence) {
        this.robots = robots;
        this.gallery = gallery;
        this.events = events;
        this.episodes = episodes;
        this.storage = storage;
        this.realtime = realtime;
        this.alerts = alerts;
        this.policies = policies;
        this.mediaRepo = mediaRepo;
        this.mediaStorage = mediaStorage;
        this.cooldown = cooldown == null || cooldown.isNegative() ? Duration.ofSeconds(60) : cooldown;
        this.alertOnUnknown = alertOnUnknown;
        this.episodeAbsence = episodeAbsence == null || episodeAbsence.isNegative()
                ? Duration.ofSeconds(30) : episodeAbsence;
        this.alertTransaction = new TransactionTemplate(transactionManager);
        this.alertTransaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    public LiveRecognitionIngestService(RobotRepository robots, LiveGalleryService gallery,
            LiveRecognitionEventRepository events, LiveRecognitionEpisodeRepository episodes, PrivateFaceStorage storage,
            HouseRealtimePublisher realtime, AlertDistributionService alerts, HousePolicyService policies,
            PlatformTransactionManager transactionManager,
            Duration cooldown, boolean alertOnUnknown, Duration episodeAbsence) {
        this(robots, gallery, events, episodes, storage, realtime, alerts, policies, null, null,
                transactionManager, cooldown, alertOnUnknown, episodeAbsence);
    }

    @Transactional(readOnly = true)
    public GalleryWorkerResponse workerGallery(Long robotId) {
        var robot = robots.findById(robotId)
                .filter(r -> r.getHouse() != null)
                .orElseThrow(() -> error(404, "ROBOT_NOT_FOUND", "Không tìm thấy robot."));
        var snap = gallery.snapshot(robot.getHouse().getHouseId());
        var entries = snap.entries().stream()
                .map(e -> new GalleryWorkerEntry(e.subjectKind(), e.subjectId(), e.displayName(),
                        Base64.getEncoder().encodeToString(FaceAiClient.encode(e.vector())), e.validUntil()))
                .toList();
        return new GalleryWorkerResponse(robotId, robot.getHouse().getHouseId(), snap.version(), snap.modelFingerprint(), entries);
    }

    /**
     * RAM-only relay for camera overlays. This deliberately does not persist an event,
     * evidence or alert; durable evidence uses {@link #ingest} instead.
     */
    @Transactional(readOnly = true)
    public TrackRelayResponse relayTracks(Long robotId, TrackBatch batch) {
        var robot = robots.findById(robotId)
                .filter(r -> r.getHouse() != null)
                .orElseThrow(() -> error(404, "ROBOT_NOT_FOUND", "Không tìm thấy robot."));
        validateTrackBatch(batch);
        Long houseId = robot.getHouse().getHouseId();
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("capturedAt", batch.capturedAt().toString());
        data.put("frameId", batch.frameId());
        data.put("galleryVersion", batch.galleryVersion());
        data.put("modelFingerprint", batch.modelFingerprint());
        data.put("tracks", batch.tracks());
        realtime.recognition(houseId, robotId, "recognition.tracks", data);
        return new TrackRelayResponse(batch.tracks().size(), Instant.now());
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
            boolean identified = Set.of("KNOWN", "VISITOR").contains(track.status());
            if (identified && (track.subjectId() == null || track.subjectKind() == null
                    || !Set.of("MEMBER", "VISITOR").contains(track.subjectKind()))) {
                throw error(400, "TRACK_IDENTITY_INVALID", "Track đã nhận diện phải có subject hợp lệ.");
            }
        }
    }

    /** Heartbeat existing UNKNOWN episodes without creating evidence rows. */
    @Transactional
    public TrackRelayResponse heartbeat(Long robotId, PresenceBatch batch) {
        robots.findById(robotId).filter(r -> r.getHouse() != null)
                .orElseThrow(() -> error(404, "ROBOT_NOT_FOUND", "Không tìm thấy robot."));
        Instant now = Instant.now();
        int accepted = 0;
        for (var item : batch.tracks()) {
            if (item.observedAt().isBefore(now.minusSeconds(30)) || item.observedAt().isAfter(now.plusSeconds(5))) {
                continue;
            }
            var episode = episodes.findByRobotIdAndCameraTrackIdAndStatus(robotId, item.trackId(), "OPEN").orElse(null);
            if (episode != null && item.observedAt().isAfter(episode.getLastSeenAt())) {
                episode.setLastSeenAt(item.observedAt());
                episode.setUpdatedAt(now);
                accepted++;
            }
        }
        closeExpiredEpisodes(now);
        return new TrackRelayResponse(accepted, now);
    }

    @Transactional
    public IngestResponse ingest(Long robotId, String eventKey, String trackId, String subjectToken, String status, String reason,
            String subjectKind, Long subjectId, String displayName, Double similarity, Double margin,
            String bboxJson, String modelFingerprint, Instant capturedAt, MultipartFile evidence) {
        if (eventKey == null || eventKey.isBlank() || eventKey.length() > 128) {
            throw error(400, "INVALID_REQUEST", "eventKey không hợp lệ.");
        }
        if (!Set.of("KNOWN", "VISITOR", "UNKNOWN", "UNVERIFIED").contains(status)) {
            throw error(400, "INVALID_REQUEST", "status nhận diện không hợp lệ.");
        }
        var existing = events.findByEventKey(eventKey.trim());
        if (existing.isPresent()) {
            var e = existing.get();
            return new IngestResponse(e.getLiveRecognitionEventId(), true, e.getStatus(), e.getAlertId());
        }
        var robot = robots.findById(robotId)
                .filter(r -> r.getHouse() != null)
                .orElseThrow(() -> error(404, "ROBOT_NOT_FOUND", "Không tìm thấy robot."));
        Long houseId = robot.getHouse().getHouseId();
        Instant when = capturedAt == null ? Instant.now() : capturedAt;
        if (trackId != null && (trackId.isBlank() || trackId.length() > 64)) {
            throw error(400, "INVALID_REQUEST", "trackId không hợp lệ.");
        }
        if (subjectToken != null && !subjectToken.matches("[0-9a-f]{64}")) {
            throw error(400, "INVALID_REQUEST", "subjectToken không hợp lệ.");
        }
        closeExpiredEpisodes(when);

        LiveRecognitionEpisode episode = null;
        boolean newEpisode = false;
        if ("UNKNOWN".equals(status) && trackId != null) {
            episode = episodes.findByRobotIdAndCameraTrackIdAndStatus(robotId, trackId, "OPEN").orElse(null);
            if (episode == null) {
                episode = new LiveRecognitionEpisode();
                episode.setHouseId(houseId);
                episode.setRobotId(robotId);
                episode.setCameraTrackId(trackId);
                episode.setSubjectToken(subjectToken);
                episode.setStatus("OPEN");
                episode.setFirstSeenAt(when);
                episode.setCreatedAt(Instant.now());
                newEpisode = true;
            }
            episode.setLastSeenAt(when);
            episode.setUpdatedAt(Instant.now());
            episode.setEventCount(episode.getEventCount() + 1);
            episodes.saveAndFlush(episode);
        }

        String evidenceKey = null;
        String evidenceType = null;
        Long evidenceSize = null;
        Long mediaId = null;
        if (evidence != null && !evidence.isEmpty()) {
            var prepared = storage.prepare(evidence);
            evidenceKey = storage.writeLiveEvidence(prepared, houseId);
            evidenceType = prepared.contentType();
            evidenceSize = (long) prepared.bytes().length;
            if (mediaStorage != null && mediaRepo != null) {
                try {
                    String objectKey = "live-evidence-" + UUID.randomUUID() + ".jpg";
                    var stored = mediaStorage.store(objectKey, evidenceType, new java.io.ByteArrayInputStream(prepared.bytes()), evidenceSize);
                    var m = new com.hsmibot.media.entity.Media();
                    m.setMediaType("IMAGE");
                    m.setFileName(objectKey);
                    m.setFilePath(stored.objectKey());
                    m.setObjectKey(stored.objectKey());
                    m.setMimeType(stored.contentType());
                    m.setFileSize(stored.size());
                    m.setStorageProvider("LOCAL_VPS");
                    m.setStorageSha256(stored.sha256());
                    m.setStorageSizeBytes(stored.size());
                    m.setUploadStatus("AVAILABLE");
                    m.setUploadedAt(LocalDateTime.now(ZoneOffset.UTC));
                    m.setCreatedAt(LocalDateTime.now(ZoneOffset.UTC));
                    m.setCapturedAt(LocalDateTime.ofInstant(when, ZoneOffset.UTC));
                    m.setMediaSource(com.hsmibot.media.service.MediaRetentionPolicy.ROBOT_EVENT);
                    m.setRetentionClass("UNKNOWN");
                    com.hsmibot.media.service.MediaRetentionPolicy.refresh(m);
                    m = mediaRepo.save(m);
                    mediaId = m.getMediaId();
                } catch (Exception ignored) {
                    // Do not fail live ingest if media row creation encounters an issue
                }
            }
        }

        var event = new LiveRecognitionEvent();
        event.setHouseId(houseId);
        event.setRobotId(robotId);
        event.setEventKey(eventKey.trim());
        event.setStatus(status);
        event.setReason(reason);
        if (subjectKind != null && !subjectKind.isBlank() && subjectId != null) {
            event.setSubjectKind(subjectKind);
            event.setSubjectId(subjectId);
        }
        event.setDisplayName(displayName);
        event.setSimilarity(similarity);
        event.setMargin(margin);
        event.setEvidenceStorageKey(evidenceKey);
        event.setEvidenceContentType(evidenceType);
        event.setEvidenceSizeBytes(evidenceSize);
        event.setMediaId(mediaId);
        event.setBboxJson(bboxJson);
        event.setModelFingerprint(modelFingerprint);
        event.setCameraTrackId(trackId);
        event.setLiveRecognitionEpisodeId(episode == null ? null : episode.getLiveRecognitionEpisodeId());
        event.setCapturedAt(when);
        event.setCreatedAt(Instant.now());
        events.saveAndFlush(event);

        Long alertId = null;
        if (alertOnUnknown && "UNKNOWN".equals(status) && (episode == null || newEpisode)) {
            String episodeKey = episode == null ? eventKey.trim() : String.valueOf(episode.getLiveRecognitionEpisodeId());
            String dedupe = "live-unknown-episode:" + robotId + ":" + episodeKey;
            String cooldownSubject = subjectToken == null ? episodeKey : subjectToken;
            String cooldownKey = "live-unknown-person:" + robotId + ":" + cooldownSubject;
            final Long evidenceMediaId = mediaId;
            try {
                // A failed alert insert marks its transaction rollback-only; keep it out of the event's.
                com.hsmibot.alert.api.AlertDispatchResponse dispatch = alertTransaction.execute(tx -> alerts.distributeEnvironmentAlert(robot, "UNKNOWN_PERSON", "WARNING",
                        "Phát hiện người lạ",
                        "Camera robot nhận diện khuôn mặt chưa có trong gallery.",
                        dedupe, cooldownKey,
                        LocalDateTime.ofInstant(Instant.now().plus(cooldown), ZoneOffset.UTC),
                        evidenceMediaId != null ? List.of(evidenceMediaId) : List.of()));
                if (dispatch != null) {
                    alertId = dispatch.alertId();
                    event.setAlertId(alertId);
                    if (episode != null) {
                        episode.setAlertId(alertId);
                        episodes.save(episode);
                    }
                }
            } catch (RuntimeException ignored) {
                // Alert path must not drop the recognition event.
            }
        }

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("eventId", event.getLiveRecognitionEventId());
        data.put("status", event.getStatus());
        data.put("reason", event.getReason() == null ? "" : event.getReason());
        data.put("subjectKind", event.getSubjectKind());
        data.put("subjectId", event.getSubjectId());
        data.put("displayName", event.getDisplayName() == null ? "" : event.getDisplayName());
        data.put("similarity", event.getSimilarity());
        data.put("hasEvidence", evidenceKey != null || mediaId != null);
        data.put("mediaId", mediaId);
        data.put("capturedAt", event.getCapturedAt().toString());
        data.put("alertId", alertId);
        data.put("episodeId", episode == null ? null : episode.getLiveRecognitionEpisodeId());
        data.put("trackId", trackId);
        realtime.recognition(houseId, robotId, "recognition.updated", data);

        return new IngestResponse(event.getLiveRecognitionEventId(), false, event.getStatus(), alertId);
    }

    private void closeExpiredEpisodes(Instant observedAt) {
        Instant cutoff = observedAt.minus(episodeAbsence);
        for (var episode : episodes.findByStatusAndLastSeenAtBefore("OPEN", cutoff)) {
            episode.setStatus("CLOSED");
            episode.setClosedAt(observedAt);
            episode.setUpdatedAt(Instant.now());
        }
    }

    @Scheduled(fixedDelayString = "${app.face.live.episode-sweep-ms:5000}")
    @Transactional
    public void closeAbsentEpisodes() {
        closeExpiredEpisodes(Instant.now());
    }

    @Transactional(readOnly = true)
    public List<EventView> list(Long accountId, Long houseId, int limit) {
        policies.require(accountId, houseId, HousePolicyService.Permission.HISTORY);
        int size = Math.min(Math.max(limit, 1), 50);
        return events.findByHouseIdOrderByCreatedAtDesc(houseId, PageRequest.of(0, size))
                .stream().map(EventView::of).toList();
    }

    @Transactional(readOnly = true)
    public byte[] evidence(Long accountId, Long houseId, Long eventId) {
        policies.require(accountId, houseId, HousePolicyService.Permission.HISTORY);
        var event = events.findByLiveRecognitionEventIdAndHouseId(eventId, houseId)
                .orElseThrow(() -> error(404, "LIVE_RECOGNITION_NOT_FOUND", "Không tìm thấy sự kiện nhận diện."));
        if (event.getEvidenceStorageKey() == null) {
            throw error(404, "EVIDENCE_NOT_FOUND", "Sự kiện không có ảnh chứng cứ.");
        }
        return storage.read(event.getEvidenceStorageKey());
    }

    @Transactional(readOnly = true)
    public String evidenceContentType(Long accountId, Long houseId, Long eventId) {
        policies.require(accountId, houseId, HousePolicyService.Permission.HISTORY);
        return events.findByLiveRecognitionEventIdAndHouseId(eventId, houseId)
                .map(LiveRecognitionEvent::getEvidenceContentType)
                .orElse("image/jpeg");
    }
}
