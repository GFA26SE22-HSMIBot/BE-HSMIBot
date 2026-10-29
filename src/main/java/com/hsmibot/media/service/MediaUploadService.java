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
import java.time.Duration;

@Service
public class MediaUploadService {
    private static final Set<String> IMAGE_TYPES = Set.of("image/jpeg", "image/png", "image/webp");
    private static final Set<String> VIDEO_TYPES = Set.of("video/mp4", "video/webm", "video/quicktime");
    private static final java.util.Map<String, String> EXTENSIONS = java.util.Map.of("image/jpeg", ".jpg", "image/png", ".png",
            "image/webp", ".webp", "video/mp4", ".mp4", "video/webm", ".webm", "video/quicktime", ".mov");
    private final MediaRepository media;
    private final SupabaseMediaStorage storage;
    private final long maxSize; private final AlertRepository alerts; private final MissionEventRepository events;

    public MediaUploadService(MediaRepository media, SupabaseMediaStorage storage, AlertRepository alerts,
                              MissionEventRepository events,
                              @Value("${app.media.max-size:26214400}") long maxSize) {
        this.media = media; this.storage = storage; this.alerts = alerts; this.events = events; this.maxSize = maxSize;
    }

    public MediaResponse uploadFromGateway(Long robotId, Long mediaId, MultipartFile file) {
        Media current = media.findById(mediaId).orElseThrow(() -> notFound());
        Association association = validateAssociation(current, robotId);
        validateFile(current, file);
        if ("AVAILABLE".equals(current.getUploadStatus()) && current.getObjectKey() != null) {
            return MediaResponse.from(current);
        }
        Media upload = begin(mediaId, robotId, association, file.getContentType().toLowerCase(Locale.ROOT), file.getSize());
        String objectKey = upload.getObjectKey();
        try {
            String url = storage.upload(objectKey, upload.getMimeType(), file.getBytes());
            return MediaResponse.from(complete(mediaId, objectKey, url));
        } catch (Exception ex) {
            markFailed(mediaId, safeMessage(ex));
            throw new ApiException(HttpStatus.BAD_GATEWAY, "MEDIA_STORAGE_UPLOAD_FAILED", "Không thể lưu media vào Supabase Storage.");
        }
    }

    @Transactional(readOnly = true)
    public SupabaseMediaStorage.Download download(Long accountId, Long mediaId) {
        Media current = media.findById(mediaId).orElseThrow(() -> notFound());
        boolean allowed = current.getAlert() != null && alerts.findAccessible(current.getAlert().getAlertId(), accountId).isPresent();
        if (current.getMissionEvent() != null) allowed |= events.existsAccessible(current.getMissionEvent().getMissionEventId(), accountId);
        if (!allowed) throw notFound();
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
        if (current.getObjectKey() == null || !"AVAILABLE".equals(current.getUploadStatus())) throw new ApiException(HttpStatus.NOT_FOUND,"MEDIA_NOT_AVAILABLE","Media chưa sẵn sàng.");
        int seconds=Math.max(30,Math.min(expiresInSeconds,3600)); var expires=LocalDateTime.now().plusSeconds(seconds);
        return new MediaDownloadUrlResponse(storage.signedUrl(current.getObjectKey(),seconds),expires);
    }

    private Media begin(Long mediaId, Long robotId, Association association, String contentType, long size) {
        return beginInTransaction(mediaId, robotId, association, contentType, size);
    }

    @Transactional
    protected Media beginInTransaction(Long mediaId, Long robotId, Association association, String contentType, long size) {
        Media m = media.findById(mediaId).orElseThrow(() -> notFound());
        // The stored object carries the type actually uploaded (a reserved VIDEO may arrive as WebM).
        m.setMimeType(contentType);
        m.setFileSize(size);
        if (m.getCapturedAt() == null) m.setCapturedAt(LocalDateTime.now());
        String extension = EXTENSIONS.get(contentType);
        if (extension != null && m.getFileName() != null && !m.getFileName().endsWith(extension))
            m.setFileName(m.getFileName().replaceFirst("\\.[A-Za-z0-9]+$", "") + extension);
        if (m.getObjectKey() == null || !m.getObjectKey().startsWith("media/house-")) {
            String reference = association.alertId() != null ? "alert-" + association.alertId() : "event-" + association.eventId();
            m.setObjectKey("media/house-" + association.houseId() + "/robot-" + robotId + "/" + reference
                    + "/media-" + mediaId + "/" + safeName(m.getFileName()));
        }
        m.setUploadStatus("UPLOADING");
        m.setUploadError(null);
        m.setUploadAttempt((m.getUploadAttempt() == null ? 0 : m.getUploadAttempt()) + 1);
        m.setLastUploadAttemptAt(LocalDateTime.now());
        return media.save(m);
    }

    @Transactional
    protected Media complete(Long mediaId, String objectKey, String url) {
        Media m = media.findById(mediaId).orElseThrow(() -> notFound());
        m.setObjectKey(objectKey);
        m.setFilePath(objectKey);
        m.setStorageUrl(url);
        m.setUploadStatus("AVAILABLE");
        m.setUploadError(null);
        m.setUploadedAt(LocalDateTime.now());
        return media.save(m);
    }

    @Transactional
    protected void markFailed(Long mediaId, String message) {
        media.findById(mediaId).ifPresent(m -> { m.setUploadStatus("FAILED"); m.setUploadError(message); media.save(m); });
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
        if (eventRobot != null && !robotId.equals(eventRobot.getRobotId())) throw new ApiException(HttpStatus.FORBIDDEN, "MEDIA_ROBOT_MISMATCH", "Media không thuộc robot này.");
        if (houseId == null) throw new ApiException(HttpStatus.FORBIDDEN, "MEDIA_ASSOCIATION_INVALID", "Media chưa liên kết đúng House.");
        Long alertId = m.getAlert() == null ? null : m.getAlert().getAlertId();
        Long eventId = m.getMissionEvent() == null ? null : m.getMissionEvent().getMissionEventId();
        if (eventId == null && m.getAlert() != null && m.getAlert().getMissionEvent() != null) eventId = m.getAlert().getMissionEvent().getMissionEventId();
        return new Association(houseId, alertId, eventId);
    }

    private void validateFile(Media m, MultipartFile file) {
        if (file == null || file.isEmpty() || file.getSize() > maxSize) throw new ApiException(HttpStatus.BAD_REQUEST, "MEDIA_FILE_INVALID", "File rỗng hoặc vượt giới hạn kích thước.");
        String type = file.getContentType() == null ? "" : file.getContentType().toLowerCase(Locale.ROOT);
        Set<String> accepted = "VIDEO".equalsIgnoreCase(m.getMediaType()) ? VIDEO_TYPES : IMAGE_TYPES;
        if (!accepted.contains(type)) throw new ApiException(HttpStatus.BAD_REQUEST, "MEDIA_TYPE_MISMATCH", "MIME type không phù hợp với mediaType.");
    }

    private static String safeName(String name) { String value = name == null ? "file" : name.replaceAll("[^A-Za-z0-9._-]", "_"); return value.length() > 120 ? value.substring(value.length() - 120) : value; }
    private static String safeMessage(Exception ex) { String text = ex.getMessage(); return text == null ? "Storage upload failed" : text.substring(0, Math.min(text.length(), 2000)); }
    private static ResourceNotFoundException notFound() { return new ResourceNotFoundException("Media not found"); }
    private record Association(Long houseId, Long alertId, Long eventId) {}
}
