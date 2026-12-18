package com.hsmibot.person;

import com.hsmibot.alert.service.AlertDistributionService;
import com.hsmibot.alert.engine.AlertCategory;
import com.hsmibot.alert.engine.AlertEngineService;
import com.hsmibot.alert.engine.AlertObservation;
import com.hsmibot.alert.engine.AlertSourceType;
import com.hsmibot.alert.repository.AlertRepository;
import com.hsmibot.face.service.PrivateFaceStorage;
import com.hsmibot.house.service.HouseAccess;
import com.hsmibot.media.entity.Media;
import com.hsmibot.media.repository.MediaRepository;
import com.hsmibot.media.service.MediaRetentionPolicy;
import com.hsmibot.media.service.MediaUploadAdmission;
import com.hsmibot.media.service.DurableMediaUploadService;
import com.hsmibot.media.service.UploadAttemptContext;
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
    private final AlertRepository alertRepo;
    private final AlertEngineService alertEngine;
    private final MediaRepository media;
    private final MediaUploadAdmission admission;
    private final DurableMediaUploadService durable;
    private final PrivateFaceStorage imageValidator;
    private final TransactionTemplate transactions;

    public PersonEventService(HouseAccess houses, RobotRepository robots, JdbcTemplate jdbc,
            AlertDistributionService alerts, AlertRepository alertRepo, MediaRepository media,
            MediaUploadAdmission admission, DurableMediaUploadService durable,
            PrivateFaceStorage imageValidator, PlatformTransactionManager manager, AlertEngineService alertEngine) {
        this.houses = houses; this.robots = robots; this.jdbc = jdbc; this.alerts = alerts;
        this.alertRepo = alertRepo; this.alertEngine = alertEngine; this.media = media; this.admission = admission;
        this.durable = durable; this.imageValidator = imageValidator;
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
                SELECT observation_id,alert_id,media_id FROM alert_observation
                WHERE source_type='PERSON_DETECTED' AND robot_id=? AND observation_key=?
                """, (rs, row) -> new Long[]{rs.getLong(1), rs.getLong(2), rs.getLong(3)}, robotId,
                    "person-event:" + robotId + ":" + eventKey);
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
            String title = "Phát hiện người";
            String message = "Camera robot phát hiện người (" + source + ").";
            Instant dispatchedAt = Instant.now();
            var dispatch = alertEngine.enabled()
                    ? alertEngine.acceptPerson(robot, new AlertObservation(AlertCategory.PRESENCE,
                            AlertSourceType.PERSON_DETECTED, robotId, houseId, dedupeKey, detectedAt,
                            "PERSON_DETECTED", title, message, confidence, null, null, null,
                            List.of(mediaId), cooldownKey, dispatchedAt.plusSeconds(60), null))
                    : alerts.distributeEnvironmentAlert(robot, "PERSON_DETECTED", "WARNING", title, message,
                            dedupeKey, cooldownKey, LocalDateTime.ofInstant(dispatchedAt, ZoneOffset.UTC),
                            LocalDateTime.ofInstant(dispatchedAt.plusSeconds(60), ZoneOffset.UTC), List.of(mediaId), detectedAt);
            Long alertId = dispatch.alertId();
            m.setAlert(alertRepo.findById(alertId).orElseThrow());
            media.save(m);
            jdbc.update("""
                INSERT INTO alert_observation(alert_id,observation_key,source_type,confidence,observed_at,
                    media_id,robot_id,config_version,image_source,bbox_json)
                VALUES (?,?,'PERSON_DETECTED',?,?,?,?,?,?,?)
                """, alertId, dedupeKey, confidence, java.sql.Timestamp.from(detectedAt),
                    mediaId, robotId, configVersion, source, bboxJson);
            Long eventId = jdbc.queryForObject("""
                SELECT observation_id FROM alert_observation
                WHERE source_type='PERSON_DETECTED' AND robot_id=? AND observation_key=?
                """, Long.class, robotId, dedupeKey);
            String key = "media/house-" + houseId + "/robot-" + robotId + "/person/media-" + mediaId + "/evidence.jpg";
            return new Created(eventId, alertId, mediaId, false, key);
        });
        if (created == null) throw new IllegalStateException("person event transaction returned null");
        String uploadStatus = upload(robotId, created.mediaId(), prepared.contentType(), prepared.bytes());
        return new Result(created.eventId(), created.alertId(), created.mediaId(), created.duplicate(), uploadStatus);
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
                SELECT e.observation_id,e.alert_id,e.video_media_id,c.enabled,c.config_version
                FROM alert_observation e
                JOIN alert a ON a.alert_id=e.alert_id
                JOIN person_detection_configuration c ON c.house_id=a.house_id
                WHERE e.source_type='PERSON_DETECTED' AND e.robot_id=? AND e.observation_key=?
                  AND a.house_id=? AND a.alert_type='PERSON_DETECTED'
                """, (rs, row) -> new Object[]{rs.getLong(1), rs.getLong(2),
                    rs.getObject(3, Long.class), rs.getBoolean(4), rs.getLong(5)}, robotId,
                    "person-event:" + robotId + ":" + eventKey, houseId);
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
                m.setAlert(alertRepo.findById((Long) row[1]).orElseThrow());
                mediaId = media.saveAndFlush(m).getMediaId();
                jdbc.update("UPDATE alert_observation SET video_media_id=? WHERE observation_id=?", mediaId, row[0]);
                alerts.linkEvidenceToAlert((Long) row[1], List.of(mediaId));
            }
            String key = "media/house-" + houseId + "/robot-" + robotId + "/person/media-" + mediaId + "/evidence.mp4";
            return new Created((Long) row[0], (Long) row[1], mediaId, row[2] != null, key);
        });
        if (created == null) throw new IllegalStateException("person video transaction returned null");
        return new VideoResult(created.mediaId(), upload(robotId, created.mediaId(), "video/mp4", bytes));
    }

    private String upload(Long robotId, Long mediaId, String contentType, byte[] bytes) {
        try {
            var attempt = admission.admit(robotId, mediaId);
            try {
                durable.upload(robotId, UploadAttemptContext.from(attempt),
                        new PreparedMultipartFile("VIDEO".equals(media.findById(mediaId).orElseThrow().getMediaType())
                                ? "evidence.mp4" : "evidence.jpg", contentType, bytes));
            } finally {
                admission.finishRequest(attempt);
            }
            return "AVAILABLE";
        } catch (IOException | RuntimeException failed) {
            return "FAILED";
        }
    }

    private record PreparedMultipartFile(String originalFilename, String contentType, byte[] bytes) implements MultipartFile {
        public String getName() { return "file"; }
        public String getOriginalFilename() { return originalFilename; }
        public String getContentType() { return contentType; }
        public boolean isEmpty() { return bytes == null || bytes.length == 0; }
        public long getSize() { return bytes == null ? 0 : bytes.length; }
        public byte[] getBytes() { return bytes.clone(); }
        public java.io.InputStream getInputStream() { return new ByteArrayInputStream(bytes); }
        public void transferTo(java.io.File dest) throws IOException { java.nio.file.Files.write(dest.toPath(), bytes); }
        public void transferTo(java.nio.file.Path dest) throws IOException { java.nio.file.Files.write(dest, bytes); }
    }

    private static int[] parseBox(String raw) {
        if (raw == null || !raw.matches("\\[\\d{1,4},\\s*\\d{1,4},\\s*\\d{1,4},\\s*\\d{1,4}\\]"))
            throw error(400, "INVALID_PERSON_BOX", "Vị trí phát hiện người không hợp lệ.");
        String[] fields = raw.substring(1, raw.length() - 1).split(",");
        return new int[]{Integer.parseInt(fields[0].trim()), Integer.parseInt(fields[1].trim()),
                Integer.parseInt(fields[2].trim()), Integer.parseInt(fields[3].trim())};
    }
}
