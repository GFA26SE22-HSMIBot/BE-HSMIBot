package com.hsmibot.person;

import com.hsmibot.alert.service.AlertDistributionService;
import com.hsmibot.face.service.PrivateFaceStorage;
import com.hsmibot.house.service.HouseAccess;
import com.hsmibot.media.entity.Media;
import com.hsmibot.media.repository.MediaRepository;
import com.hsmibot.media.service.MediaRetentionPolicy;
import com.hsmibot.media.service.MediaStorage;
import com.hsmibot.robot.repository.RobotRepository;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.multipart.MultipartFile;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;

import static com.hsmibot.house.service.HouseAccess.error;

/** Validates current desired state before alert creation; stores source-matched JPEG evidence. */
@Service
public class PersonEventService {
    private final HouseAccess houses;
    private final RobotRepository robots;
    private final JdbcTemplate jdbc;
    private final AlertDistributionService alerts;
    private final MediaRepository media;
    private final MediaStorage storage;
    private final PrivateFaceStorage imageValidator;
    private final TransactionTemplate transactions;

    public PersonEventService(HouseAccess houses, RobotRepository robots, JdbcTemplate jdbc,
            AlertDistributionService alerts, MediaRepository media, MediaStorage storage,
            PrivateFaceStorage imageValidator, PlatformTransactionManager manager) {
        this.houses = houses; this.robots = robots; this.jdbc = jdbc; this.alerts = alerts;
        this.media = media; this.storage = storage; this.imageValidator = imageValidator;
        this.transactions = new TransactionTemplate(manager);
    }

    public record Result(Long eventId, Long alertId, Long imageMediaId, boolean duplicate, String imageStatus) {}
    public record VideoResult(Long videoMediaId, String uploadStatus) {}
    private record Created(Long eventId, Long alertId, Long mediaId, boolean duplicate, String key) {}

    public Result ingest(Long robotId, String eventKey, long configVersion, String source,
                         double confidence, String bboxJson, Instant detectedAt, MultipartFile image) {
        if (robotId == null || robotId <= 0 || eventKey == null || !eventKey.matches("[a-fA-F0-9-]{36}")
                || !("RGB".equals(source) || "IR".equals(source)) || !Double.isFinite(confidence)
                || confidence < 0 || confidence > 1 || configVersion < 0 || detectedAt == null)
            throw error(400, "INVALID_PERSON_EVENT", "Sự kiện phát hiện người không hợp lệ.");
        Instant now = Instant.now();
        if (detectedAt.isBefore(now.minusSeconds(30)) || detectedAt.isAfter(now.plusSeconds(3)))
            throw error(400, "STALE_PERSON_EVENT", "Sự kiện phát hiện người đã quá cũ.");
        var prepared = imageValidator.prepare(image);
        int[] box = parseBox(bboxJson);
        if (box[0] < 0 || box[1] < 0 || box[2] <= box[0] || box[3] <= box[1]
                || box[2] > prepared.width() || box[3] > prepared.height())
            throw error(400, "INVALID_PERSON_BOX", "Vị trí phát hiện người không hợp lệ.");

        Created created = transactions.execute(tx -> {
            var robot = robots.findById(robotId).filter(r -> r.getHouse() != null)
                    .orElseThrow(() -> error(404, "ROBOT_NOT_FOUND", "Không tìm thấy robot."));
            Long houseId = robot.getHouse().getHouseId();
            houses.lock(houseId); // Serialize against OWNER OFF and House transfer.
            var config = jdbc.query("""
                SELECT enabled,config_version,source_mode FROM person_detection_configuration WHERE house_id=?
                """, (rs, row) -> new Object[]{rs.getBoolean(1), rs.getLong(2), rs.getString(3)}, houseId);
            if (config.isEmpty() || !(Boolean) config.get(0)[0]
                    || (Long) config.get(0)[1] != configVersion)
                throw error(409, "PERSON_DISABLED_OR_STALE", "Giám sát người đã tắt hoặc cấu hình đã thay đổi.");
            if ("RGB".equals(config.get(0)[2]) && !"RGB".equals(source)
                    || "IR".equals(config.get(0)[2]) && !"IR".equals(source))
                throw error(409, "PERSON_SOURCE_CONFLICT", "Nguồn ảnh không khớp cấu hình.");
            var existing = jdbc.query("""
                SELECT event_id,alert_id,image_media_id FROM person_detection_event
                WHERE robot_id=? AND event_key=?
                """, (rs, row) -> new Long[]{rs.getLong(1), rs.getLong(2), rs.getLong(3)}, robotId, eventKey);
            if (!existing.isEmpty()) {
                var e = existing.get(0);
                return new Created(e[0], e[1], e[2], true,
                        "media/house-" + houseId + "/robot-" + robotId + "/person/media-" + e[2] + "/evidence.jpg");
            }
            var m = new Media();
            m.setMediaType("IMAGE"); m.setFileName("evidence.jpg"); m.setMimeType(prepared.contentType());
            m.setFileSize((long) prepared.bytes().length); m.setUploadStatus("PENDING"); m.setUploadAttempt(0);
            m.setCreatedAt(LocalDateTime.now(ZoneOffset.UTC));
            m.setCapturedAt(LocalDateTime.ofInstant(detectedAt, ZoneOffset.UTC));
            m.setMediaSource(MediaRetentionPolicy.ROBOT_EVENT); m.setRetentionClass("PERSON");
            Long mediaId = media.saveAndFlush(m).getMediaId();
            String dedupeKey = "person-event:" + robotId + ":" + eventKey;
            String cooldownKey = "person-episode:" + robotId;
            var dispatch = alerts.distributeEnvironmentAlert(robot, "PERSON_DETECTED", "WARNING",
                    "Phát hiện người", "Camera robot phát hiện người (" + source + ").",
                    dedupeKey, cooldownKey, LocalDateTime.now(ZoneOffset.UTC),
                    LocalDateTime.now(ZoneOffset.UTC).plusSeconds(60), List.of(mediaId));
            Long alertId = dispatch.alertId();
            jdbc.update("""
                INSERT INTO person_detection_event(house_id,robot_id,event_key,config_version,source,
                    confidence,bbox_json,image_media_id,alert_id,detected_at)
                VALUES (?,?,?,?,?,?,?,?,?,?)
                """, houseId, robotId, eventKey, configVersion, source, confidence, bboxJson,
                    mediaId, alertId, java.sql.Timestamp.from(detectedAt));
            Long eventId = jdbc.queryForObject("""
                SELECT event_id FROM person_detection_event WHERE robot_id=? AND event_key=?
                """, Long.class, robotId, eventKey);
            String key = "media/house-" + houseId + "/robot-" + robotId + "/person/media-" + mediaId + "/evidence.jpg";
            return new Created(eventId, alertId, mediaId, false, key);
        });
        if (created == null) throw new IllegalStateException("person event transaction returned null");
        String uploadStatus = upload(created.mediaId(), created.key(), prepared);
        return new Result(created.eventId(), created.alertId(), created.mediaId(), created.duplicate(), uploadStatus);
    }

    private String upload(Long mediaId, String key, PrivateFaceStorage.Prepared prepared) {
        return upload(mediaId, key, prepared.contentType(), prepared.bytes());
    }

    public VideoResult ingestVideo(Long robotId, String eventKey, long configVersion, MultipartFile video) {
        if (robotId == null || robotId <= 0 || eventKey == null || !eventKey.matches("[a-fA-F0-9-]{36}")
                || configVersion < 0 || video == null || video.isEmpty() || video.getSize() > 20_971_520)
            throw error(400, "INVALID_PERSON_VIDEO", "Video bằng chứng không hợp lệ.");
        byte[] bytes;
        try { bytes = video.getBytes(); } catch (IOException e) {
            throw error(400, "INVALID_PERSON_VIDEO", "Không đọc được video bằng chứng.");
        }
        if (bytes.length < 12 || bytes.length > 20_971_520
                || bytes[4] != 'f' || bytes[5] != 't' || bytes[6] != 'y' || bytes[7] != 'p')
            throw error(415, "INVALID_PERSON_VIDEO", "Chỉ nhận video MP4 hợp lệ.");
        Created created = transactions.execute(tx -> {
            var robot = robots.findById(robotId).filter(r -> r.getHouse() != null)
                    .orElseThrow(() -> error(404, "ROBOT_NOT_FOUND", "Không tìm thấy robot."));
            Long houseId = robot.getHouse().getHouseId();
            houses.lock(houseId);
            var rows = jdbc.query("""
                SELECT e.event_id,e.alert_id,e.video_media_id,c.enabled,c.config_version
                FROM person_detection_event e JOIN person_detection_configuration c ON c.house_id=e.house_id
                WHERE e.robot_id=? AND e.event_key=? AND e.house_id=?
                """, (rs, row) -> new Object[]{rs.getLong(1), rs.getLong(2),
                    rs.getObject(3, Long.class), rs.getBoolean(4), rs.getLong(5)}, robotId, eventKey, houseId);
            if (rows.isEmpty() || !(Boolean) rows.get(0)[3] || (Long) rows.get(0)[4] != configVersion)
                throw error(409, "PERSON_DISABLED_OR_STALE", "Giám sát người đã tắt hoặc cấu hình đã thay đổi.");
            Object[] row = rows.get(0);
            Long mediaId = (Long) row[2];
            if (mediaId == null) {
                var m = new Media();
                m.setMediaType("VIDEO"); m.setFileName("evidence.mp4"); m.setMimeType("video/mp4");
                m.setFileSize((long) bytes.length); m.setUploadStatus("PENDING"); m.setUploadAttempt(0);
                m.setCreatedAt(LocalDateTime.now(ZoneOffset.UTC));
                m.setMediaSource(MediaRetentionPolicy.ROBOT_EVENT); m.setRetentionClass("PERSON");
                mediaId = media.saveAndFlush(m).getMediaId();
                jdbc.update("UPDATE person_detection_event SET video_media_id=? WHERE event_id=?", mediaId, row[0]);
                alerts.linkEvidenceToAlert((Long) row[1], List.of(mediaId));
            }
            String key = "media/house-" + houseId + "/robot-" + robotId + "/person/media-" + mediaId + "/evidence.mp4";
            return new Created((Long) row[0], (Long) row[1], mediaId, row[2] != null, key);
        });
        if (created == null) throw new IllegalStateException("person video transaction returned null");
        return new VideoResult(created.mediaId(), upload(created.mediaId(), created.key(), "video/mp4", bytes));
    }

    private String upload(Long mediaId, String key, String contentType, byte[] bytes) {
        var current = media.findById(mediaId).orElseThrow();
        if ("AVAILABLE".equals(current.getUploadStatus())) return "AVAILABLE";
        try {
            var stored = storage.store(key, contentType,
                    new ByteArrayInputStream(bytes), bytes.length);
            transactions.executeWithoutResult(tx -> media.lockById(mediaId).ifPresent(m -> {
                m.setObjectKey(stored.objectKey()); m.setFilePath(stored.objectKey());
                m.setMimeType(stored.contentType()); m.setFileSize(stored.size());
                m.setStorageProvider("LOCAL_VPS"); m.setStorageSha256(stored.sha256());
                m.setStorageSizeBytes(stored.size()); m.setUploadStatus("AVAILABLE");
                m.setUploadError(null); m.setUploadedAt(LocalDateTime.now(ZoneOffset.UTC));
                MediaRetentionPolicy.refresh(m);
            }));
            return "AVAILABLE";
        } catch (IOException | RuntimeException failed) {
            transactions.executeWithoutResult(tx -> media.lockById(mediaId).ifPresent(m -> {
                m.setUploadStatus("FAILED"); m.setUploadError("Evidence storage failed");
            }));
            return "FAILED";
        }
    }

    private static int[] parseBox(String raw) {
        if (raw == null || !raw.matches("\\[\\d{1,4},\\s*\\d{1,4},\\s*\\d{1,4},\\s*\\d{1,4}\\]"))
            throw error(400, "INVALID_PERSON_BOX", "Vị trí phát hiện người không hợp lệ.");
        String[] fields = raw.substring(1, raw.length() - 1).split(",");
        return new int[]{Integer.parseInt(fields[0].trim()), Integer.parseInt(fields[1].trim()),
                Integer.parseInt(fields[2].trim()), Integer.parseInt(fields[3].trim())};
    }
}
