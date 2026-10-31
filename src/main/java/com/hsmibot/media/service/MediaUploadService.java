package com.hsmibot.media.service;

import com.hsmibot.alert.service.AlertService.ResourceNotFoundException;
import com.hsmibot.media.api.MediaResponse;
import com.hsmibot.media.entity.Media;
import com.hsmibot.media.repository.MediaRepository;
import com.hsmibot.alert.repository.AlertRepository;
import com.hsmibot.mission.repository.MissionEventRepository;
import com.hsmibot.robot.entity.Robot;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;
import com.hsmibot.common.api.ApiException;

import java.time.LocalDateTime;
import java.util.Locale;
import java.util.Set;
import com.hsmibot.media.api.MediaDownloadUrlResponse;
import java.time.ZoneOffset;

@Service
public class MediaUploadService {
    private static final Set<String> IMAGE_TYPES = Set.of("image/jpeg", "image/png", "image/webp");
    private static final Set<String> VIDEO_TYPES = Set.of("video/mp4", "video/webm", "video/quicktime");
    private static final java.util.Map<String, String> EXTENSIONS = java.util.Map.of("image/jpeg", ".jpg", "image/png", ".png",
            "image/webp", ".webp", "video/mp4", ".mp4", "video/webm", ".webm", "video/quicktime", ".mov");
    private final MediaRepository media;
    private final SupabaseMediaStorage storage;
    private final com.hsmibot.house.service.HousePolicyService policies;
    private final long maxSize; private final AlertRepository alerts; private final MissionEventRepository events;

    public MediaUploadService(MediaRepository media, SupabaseMediaStorage storage, AlertRepository alerts,
                              MissionEventRepository events,
                              com.hsmibot.house.service.HousePolicyService policies,
                              @Value("${app.media.max-size:26214400}") long maxSize) {
        this.media = media; this.storage = storage; this.alerts = alerts; this.events = events; this.policies = policies; this.maxSize = maxSize;
    }

    // Serialize retries for one reserved media. Keep associations attached with open-in-view=false;
    // storage requests are bounded, and a failed upload must commit FAILED before returning 502.
    @Transactional(noRollbackFor = ApiException.class)
    public MediaResponse uploadFromGateway(Long robotId, Long mediaId, MultipartFile file) {
        Media current = media.lockById(mediaId).orElseThrow(() -> notFound());
        Association association = validateAssociation(current, robotId);
        validateFile(current, file);
        if ("AVAILABLE".equals(current.getUploadStatus()) && current.getObjectKey() != null) {
            return MediaResponse.from(current);
        }
        // Removed by retention: a late Robot retry must not bring the evidence back.
        if ("DELETED".equals(current.getUploadStatus())) throw new ApiException(HttpStatus.CONFLICT, "MEDIA_DELETED", "Media đã bị xóa.");
        Media upload = begin(current, robotId, association, file.getContentType().toLowerCase(Locale.ROOT), file.getSize());
        String objectKey = upload.getObjectKey();
        try {
            String url = storage.upload(objectKey, upload.getMimeType(), file.getBytes());
            return MediaResponse.from(complete(current, objectKey, url));
        } catch (Exception ex) {
            markFailed(current);
            throw new ApiException(HttpStatus.BAD_GATEWAY, "MEDIA_STORAGE_UPLOAD_FAILED", "Không thể lưu media vào Supabase Storage.");
        }
    }

    @Transactional(readOnly = true)
    public SupabaseMediaStorage.Download download(Long accountId, Long mediaId) {
        Media current = media.findById(mediaId).orElseThrow(() -> notFound());
        boolean allowed = current.getAlert() != null && alerts.findAccessible(current.getAlert().getAlertId(), accountId).isPresent();
        if (current.getMissionEvent() != null) allowed |= events.existsAccessible(current.getMissionEvent().getMissionEventId(), accountId);
        if (!allowed) throw notFound();
        policies.require(accountId, house(current), com.hsmibot.house.service.HousePolicyService.Permission.MEDIA);
        if (current.getObjectKey() == null || !"AVAILABLE".equals(current.getUploadStatus())) {
            throw new ApiException(HttpStatus.NOT_FOUND, "MEDIA_NOT_AVAILABLE", "Media chưa sẵn sàng.");
        }
        return storage.download(current.getObjectKey(), current.getMimeType());
    }
    @Transactional(readOnly = true)
    public MediaDownloadUrlResponse downloadUrl(Long accountId, Long mediaId, int expiresInSeconds) {
        Media current = media.findById(mediaId).orElseThrow(() -> notFound());
        boolean allowed = current.getAlert() != null && alerts.findAccessible(current.getAlert().getAlertId(), accountId).isPresent();
        if (current.getMissionEvent() != null) allowed |= events.existsAccessible(current.getMissionEvent().getMissionEventId(), accountId);
        if (!allowed) throw notFound();
        policies.require(accountId, house(current), com.hsmibot.house.service.HousePolicyService.Permission.MEDIA);
        if (current.getObjectKey() == null || !"AVAILABLE".equals(current.getUploadStatus())) throw new ApiException(HttpStatus.NOT_FOUND,"MEDIA_NOT_AVAILABLE","Media chưa sẵn sàng.");
        int seconds=Math.max(30,Math.min(expiresInSeconds,3600)); var expires=LocalDateTime.now(ZoneOffset.UTC).plusSeconds(seconds);
        return new MediaDownloadUrlResponse(storage.signedUrl(current.getObjectKey(),seconds),expires);
    }

    private Media begin(Media m, Long robotId, Association association, String contentType, long size) {
        // The stored object carries the type actually uploaded (a reserved VIDEO may arrive as WebM).
        m.setMimeType(contentType);
        m.setFileSize(size);
        if (m.getCapturedAt() == null) m.setCapturedAt(LocalDateTime.now(ZoneOffset.UTC));
        String extension = EXTENSIONS.get(contentType);
        if (extension != null && m.getFileName() != null && !m.getFileName().endsWith(extension))
            m.setFileName(m.getFileName().replaceFirst("\\.[A-Za-z0-9]+$", "") + extension);
        if (m.getObjectKey() == null || !m.getObjectKey().startsWith("media/house-")) {
            String reference = association.alertId() != null ? "alert-" + association.alertId() : "event-" + association.eventId();
            m.setObjectKey("media/house-" + association.houseId() + "/robot-" + robotId + "/" + reference
                    + "/media-" + m.getMediaId() + "/" + safeName(m.getFileName()));
        }
        m.setUploadStatus("UPLOADING");
        m.setUploadError(null);
        m.setUploadAttempt((m.getUploadAttempt() == null ? 0 : m.getUploadAttempt()) + 1);
        m.setLastUploadAttemptAt(LocalDateTime.now(ZoneOffset.UTC));
        return media.save(m);
    }

    private Media complete(Media m, String objectKey, String url) {
        m.setObjectKey(objectKey);
        m.setFilePath(objectKey);
        m.setStorageUrl(url);
        m.setUploadStatus("AVAILABLE");
        m.setUploadError(null);
        m.setUploadedAt(LocalDateTime.now(ZoneOffset.UTC));
        MediaRetentionPolicy.refresh(m); // retention counts from the successful upload
        return media.save(m);
    }

    private void markFailed(Media m) {
        m.setUploadStatus("FAILED");
        // Storage exception messages can contain upstream credentials or signed URLs.
        m.setUploadError("Storage upload failed");
        media.save(m);
    }

    private Association validateAssociation(Media m, Long robotId) {
        Long houseId = null;
        if (m.getAlert() != null && m.getAlert().getHouse() != null) houseId = m.getAlert().getHouse().getHouseId();
        Robot eventRobot = m.getMissionEvent() == null ? null : m.getMissionEvent().getRobot();
        if (eventRobot == null && m.getMissionEvent() != null && m.getMissionEvent().getMission() != null) eventRobot = m.getMissionEvent().getMission().getRobot();
        if (eventRobot == null && m.getAlert() != null && m.getAlert().getMissionEvent() != null) {
            eventRobot = m.getAlert().getMissionEvent().getRobot();
            if (eventRobot == null && m.getAlert().getMissionEvent().getMission() != null) eventRobot = m.getAlert().getMissionEvent().getMission().getRobot();
        }
        if (houseId == null && eventRobot != null && eventRobot.getHouse() != null) houseId = eventRobot.getHouse().getHouseId();
        if (eventRobot == null || !robotId.equals(eventRobot.getRobotId())) throw new ApiException(HttpStatus.FORBIDDEN, "MEDIA_ROBOT_MISMATCH", "Media không thuộc robot này.");
        if (houseId == null) throw new ApiException(HttpStatus.FORBIDDEN, "MEDIA_ASSOCIATION_INVALID", "Media chưa liên kết đúng House.");
        Long alertId = m.getAlert() == null ? null : m.getAlert().getAlertId();
        Long eventId = m.getMissionEvent() == null ? null : m.getMissionEvent().getMissionEventId();
        if (eventId == null && m.getAlert() != null && m.getAlert().getMissionEvent() != null) eventId = m.getAlert().getMissionEvent().getMissionEventId();
        return new Association(houseId, alertId, eventId);
    }

    private Long house(Media m) {
        if (m.getAlert() != null && m.getAlert().getHouse() != null) return m.getAlert().getHouse().getHouseId();
        var event = m.getMissionEvent() != null ? m.getMissionEvent() : m.getAlert() == null ? null : m.getAlert().getMissionEvent();
        Robot robot = event == null ? null : event.getRobot() != null ? event.getRobot() : event.getMission() == null ? null : event.getMission().getRobot();
        if (robot == null || robot.getHouse() == null) throw notFound();
        return robot.getHouse().getHouseId();
    }

    private void validateFile(Media m, MultipartFile file) {
        if (file == null || file.isEmpty() || file.getSize() > maxSize) throw new ApiException(HttpStatus.BAD_REQUEST, "MEDIA_FILE_INVALID", "File rỗng hoặc vượt giới hạn kích thước.");
        String type = file.getContentType() == null ? "" : file.getContentType().toLowerCase(Locale.ROOT);
        Set<String> accepted = "VIDEO".equalsIgnoreCase(m.getMediaType()) ? VIDEO_TYPES : IMAGE_TYPES;
        if (!accepted.contains(type)) throw new ApiException(HttpStatus.BAD_REQUEST, "MEDIA_TYPE_MISMATCH", "MIME type không phù hợp với mediaType.");
    }

    private static String safeName(String name) { String value = name == null ? "file" : name.replaceAll("[^A-Za-z0-9._-]", "_"); return value.length() > 120 ? value.substring(value.length() - 120) : value; }
    private static ResourceNotFoundException notFound() { return new ResourceNotFoundException("Media not found"); }
    private record Association(Long houseId, Long alertId, Long eventId) {}
}
