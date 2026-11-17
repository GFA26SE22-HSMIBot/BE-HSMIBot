package com.hsmibot.face.live;

import com.hsmibot.alert.service.AlertDistributionService;
import com.hsmibot.face.live.dto.LiveRecognitionDtos.EventView;
import com.hsmibot.face.live.dto.LiveRecognitionDtos.GalleryWorkerEntry;
import com.hsmibot.face.live.dto.LiveRecognitionDtos.GalleryWorkerResponse;
import com.hsmibot.face.live.dto.LiveRecognitionDtos.IngestResponse;
import com.hsmibot.face.live.entity.LiveRecognitionEvent;
import com.hsmibot.face.live.repository.LiveRecognitionEventRepository;
import com.hsmibot.face.recognition.FaceAiClient;
import com.hsmibot.face.service.PrivateFaceStorage;
import com.hsmibot.house.service.HouseAccess;
import com.hsmibot.realtime.HouseRealtimePublisher;
import com.hsmibot.robot.repository.RobotRepository;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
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
    private final PrivateFaceStorage storage;
    private final HouseRealtimePublisher realtime;
    private final AlertDistributionService alerts;
    private final HouseAccess access;
    private final Duration cooldown;
    private final boolean alertOnUnknown;

    public LiveRecognitionIngestService(RobotRepository robots, LiveGalleryService gallery,
            LiveRecognitionEventRepository events, PrivateFaceStorage storage,
            HouseRealtimePublisher realtime, AlertDistributionService alerts, HouseAccess access,
            @Value("${app.face.live.alert-cooldown:PT60S}") Duration cooldown,
            @Value("${app.face.live.alert-on-unknown:true}") boolean alertOnUnknown) {
        this.robots = robots;
        this.gallery = gallery;
        this.events = events;
        this.storage = storage;
        this.realtime = realtime;
        this.alerts = alerts;
        this.access = access;
        this.cooldown = cooldown == null || cooldown.isNegative() ? Duration.ofSeconds(60) : cooldown;
        this.alertOnUnknown = alertOnUnknown;
    }

    @Transactional(readOnly = true)
    public GalleryWorkerResponse workerGallery(Long robotId) {
        var robot = robots.findById(robotId)
                .filter(r -> r.getHouse() != null)
                .orElseThrow(() -> error(404, "ROBOT_NOT_FOUND", "Không tìm thấy robot."));
        var snap = gallery.snapshot(robot.getHouse().getHouseId());
        var entries = snap.entries().stream()
                .map(e -> new GalleryWorkerEntry(e.subjectKind(), e.subjectId(), e.displayName(),
                        Base64.getEncoder().encodeToString(FaceAiClient.encode(e.vector()))))
                .toList();
        return new GalleryWorkerResponse(snap.version(), snap.modelFingerprint(), entries);
    }

    @Transactional
    public IngestResponse ingest(Long robotId, String eventKey, String status, String reason,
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

        String evidenceKey = null;
        String evidenceType = null;
        Long evidenceSize = null;
        if (evidence != null && !evidence.isEmpty()) {
            var prepared = storage.prepare(evidence);
            evidenceKey = storage.writeLiveEvidence(prepared, houseId);
            evidenceType = prepared.contentType();
            evidenceSize = (long) prepared.bytes().length;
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
        event.setBboxJson(bboxJson);
        event.setModelFingerprint(modelFingerprint);
        event.setCapturedAt(when);
        event.setCreatedAt(Instant.now());
        events.saveAndFlush(event);

        Long alertId = null;
        if (alertOnUnknown && "UNKNOWN".equals(status)) {
            String dedupe = "live-unknown:" + robotId + ":" + (when.getEpochSecond() / Math.max(1, cooldown.getSeconds()));
            String cooldownKey = "live-unknown:" + robotId;
            try {
                var dispatch = alerts.distributeEnvironmentAlert(robot, "UNKNOWN_PERSON", "WARNING",
                        "Phát hiện người lạ",
                        "Camera robot nhận diện khuôn mặt chưa có trong gallery.",
                        dedupe, cooldownKey,
                        LocalDateTime.ofInstant(Instant.now().plus(cooldown), ZoneOffset.UTC));
                alertId = dispatch.alertId();
                event.setAlertId(alertId);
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
        data.put("hasEvidence", evidenceKey != null);
        data.put("capturedAt", event.getCapturedAt().toString());
        data.put("alertId", alertId);
        realtime.recognition(houseId, robotId, "recognition.updated", data);

        return new IngestResponse(event.getLiveRecognitionEventId(), false, event.getStatus(), alertId);
    }

    @Transactional(readOnly = true)
    public List<EventView> list(Long accountId, Long houseId, int limit) {
        access.member(accountId, houseId);
        int size = Math.min(Math.max(limit, 1), 50);
        return events.findByHouseIdOrderByCreatedAtDesc(houseId, PageRequest.of(0, size))
                .stream().map(EventView::of).toList();
    }

    @Transactional(readOnly = true)
    public byte[] evidence(Long accountId, Long houseId, Long eventId) {
        access.member(accountId, houseId);
        var event = events.findByLiveRecognitionEventIdAndHouseId(eventId, houseId)
                .orElseThrow(() -> error(404, "LIVE_RECOGNITION_NOT_FOUND", "Không tìm thấy sự kiện nhận diện."));
        if (event.getEvidenceStorageKey() == null) {
            throw error(404, "EVIDENCE_NOT_FOUND", "Sự kiện không có ảnh chứng cứ.");
        }
        return storage.read(event.getEvidenceStorageKey());
    }

    @Transactional(readOnly = true)
    public String evidenceContentType(Long accountId, Long houseId, Long eventId) {
        access.member(accountId, houseId);
        return events.findByLiveRecognitionEventIdAndHouseId(eventId, houseId)
                .map(LiveRecognitionEvent::getEvidenceContentType)
                .orElse("image/jpeg");
    }
}
