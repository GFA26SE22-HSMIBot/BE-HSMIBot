package com.hsmibot.media.service;

import com.hsmibot.alert.service.AlertService.ResourceNotFoundException;
import com.hsmibot.common.api.ApiException;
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
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.io.InputStream;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;

@Service
public class MediaUploadService {
    private static final Set<String> IMAGE_TYPES = Set.of("image/jpeg", "image/png", "image/webp");
    private static final Set<String> VIDEO_TYPES = Set.of("video/mp4", "video/webm", "video/quicktime");
    private static final java.util.Map<String, String> EXTENSIONS = java.util.Map.of("image/jpeg", ".jpg", "image/png", ".png",
            "image/webp", ".webp", "video/mp4", ".mp4", "video/webm", ".webm", "video/quicktime", ".mov");
    private final MediaRepository media;
    private final MediaStorage storage;
    private final com.hsmibot.house.service.HousePolicyService policies;
    private final long maxSize;
    private final AlertRepository alerts;
    private final MissionEventRepository events;
    private final MediaOperationLock operationLock;
    private final TransactionTemplate write;
    private final com.hsmibot.face.live.repository.LiveRecognitionEventRepository liveEvents;
    private final com.hsmibot.fire.live.repository.LiveFireEventRepository liveFireEvents;

    public MediaUploadService(MediaRepository media, MediaStorage storage, AlertRepository alerts, MissionEventRepository events,
                              com.hsmibot.house.service.HousePolicyService policies, MediaOperationLock operationLock,
                              PlatformTransactionManager manager,
                              @Value("${app.media.max-size:26214400}") long maxSize) {
        this(media,storage,alerts,events,policies,operationLock,manager,maxSize,null,null);
    }

    @org.springframework.beans.factory.annotation.Autowired
    public MediaUploadService(MediaRepository media, MediaStorage storage, AlertRepository alerts, MissionEventRepository events,
                              com.hsmibot.house.service.HousePolicyService policies, MediaOperationLock operationLock,
                              PlatformTransactionManager manager,
                              @Value("${app.media.max-size:26214400}") long maxSize,
                              com.hsmibot.face.live.repository.LiveRecognitionEventRepository liveEvents,
                              com.hsmibot.fire.live.repository.LiveFireEventRepository liveFireEvents) {
        this.media = media; this.storage = storage; this.alerts = alerts; this.events = events; this.policies = policies; this.maxSize = maxSize;
        this.operationLock = operationLock; this.write = new TransactionTemplate(manager);
        this.liveEvents = liveEvents;
        this.liveFireEvents = liveFireEvents;
    }

    public MediaResponse uploadFromGateway(Long robotId, Long mediaId, MultipartFile file) {
        requireNoTransaction();
        return operationLock.withLock(mediaId, () -> {
            UploadResult result = write.execute(status -> {
                try { return new UploadResult(uploadLocked(robotId, mediaId, file), null); }
                catch (ApiException e) { return new UploadResult(null, e); }
            });
            if (result.error() != null) throw result.error();
            return result.response();
        });
    }

    private MediaResponse uploadLocked(Long robotId, Long mediaId, MultipartFile file) {
        Media current = media.lockById(mediaId).orElseThrow(MediaUploadService::notFound);
        Association association = validateAssociation(current, robotId);
        validateFile(current, file);
        if ("DELETED".equals(current.getUploadStatus())) throw new ApiException(HttpStatus.CONFLICT, "MEDIA_DELETED", "Media đã bị xóa.");

        String contentType = file.getContentType().toLowerCase(Locale.ROOT);
        boolean wasAvailable = "AVAILABLE".equals(current.getUploadStatus());
        if (wasAvailable && !"LOCAL_VPS".equals(current.getStorageProvider()))
            throw new ApiException(HttpStatus.CONFLICT, "MEDIA_PROVIDER_UNKNOWN", "Media lịch sử chưa được xác minh trên VPS storage.");
        if (wasAvailable && ((current.getMimeType() != null && !current.getMimeType().equals(contentType(file)))
                || (current.getStorageSizeBytes() != null && current.getStorageSizeBytes() != file.getSize())))
            throw new ApiException(HttpStatus.CONFLICT, "MEDIA_CONTENT_CONFLICT", "Media ID đã được lưu với metadata khác.");
        String objectKey = wasAvailable ? current.getObjectKey() : begin(current, robotId, association, contentType, file.getSize()).getObjectKey();
        if (objectKey == null) throw new ApiException(HttpStatus.CONFLICT, "MEDIA_MISSING", "Media chưa có object key hợp lệ.");
        try (InputStream input = file.getInputStream()) {
            if (wasAvailable && !storage.exists(objectKey)) {
                current.setUploadStatus("MISSING");
                current.setUploadError("Stored object missing");
                media.save(current);
                throw new ApiException(HttpStatus.CONFLICT, "MEDIA_MISSING", "File media không còn trên VPS.");
            }
            MediaStorage.StoredObject stored = storage.store(objectKey, contentType, input, file.getSize());
            if (wasAvailable && current.getStorageSha256() != null && !current.getStorageSha256().equals(stored.sha256()))
                throw new ApiException(HttpStatus.CONFLICT, "MEDIA_CONTENT_CONFLICT", "Media ID đã được lưu với nội dung khác.");
            return MediaResponse.from(complete(current, stored));
        } catch (ApiException e) {
            throw e;
        } catch (java.nio.file.FileAlreadyExistsException e) {
            throw new ApiException(HttpStatus.CONFLICT, "MEDIA_CONTENT_CONFLICT", "Media ID đã được lưu với nội dung khác.");
        } catch (IOException e) {
            if (!wasAvailable) markFailed(current);
            throw new ApiException(HttpStatus.BAD_GATEWAY, "MEDIA_STORAGE_UPLOAD_FAILED", "Không thể lưu media vào VPS storage.");
        } catch (Exception e) {
            if (!wasAvailable) markFailed(current);
            throw new ApiException(HttpStatus.BAD_GATEWAY, "MEDIA_STORAGE_UPLOAD_FAILED", "Không thể lưu media vào VPS storage.");
        }
    }

    /**
     * Authorizes read access for an AVAILABLE VPS media without acquiring write row locks or opening storage streams.
     */
    @Transactional(readOnly = true)
    public ReadableMeta inspectReadable(Long accountId, Long mediaId) {
        Media current = media.findById(mediaId).orElseThrow(MediaUploadService::notFound);
        authorizeRead(current, accountId);
        validateReadableState(current);
        Long size = current.getStorageSizeBytes() == null ? current.getFileSize() : current.getStorageSizeBytes();
        return new ReadableMeta(current.getMimeType(), size);
    }

    public Download download(Long accountId, Long mediaId) {
        requireNoTransaction();
        return operationLock.withLock(mediaId, () -> {
            Download file = write.execute(status -> downloadLocked(accountId, mediaId));
            if (file == null || file.stream() == null) return file;
            return new Download(operationLock.guardStream(mediaId, file.stream()), file.contentType(), file.size(), file.sha256());
        });
    }

    private Download downloadLocked(Long accountId, Long mediaId) {
        Media current = media.lockById(mediaId).orElseThrow(MediaUploadService::notFound);
        authorizeRead(current, accountId);
        validateReadableState(current);
        try {
            if (!storage.exists(current.getObjectKey())) {
                if (!"LOCAL_VPS".equals(current.getStorageProvider()))
                    throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "LEGACY_MEDIA_PROVIDER_UNKNOWN", "Chưa xác định được nơi lưu media lịch sử.");
                current.setUploadStatus("MISSING"); current.setUploadError("Stored object missing"); media.save(current);
                return new Download(null, null, null);
            }
            return new Download(storage.open(current.getObjectKey()), current.getMimeType(), current.getStorageSizeBytes() == null ? current.getFileSize() : current.getStorageSizeBytes(), current.getStorageSha256());
        } catch (IOException e) {
            throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "MEDIA_STORAGE_UNAVAILABLE", "Không thể đọc media lúc này.");
        }
    }

    @Transactional(readOnly = true)
    public void downloadUrl(Long accountId, Long mediaId, int expiresInSeconds) {
        Media current = media.findById(mediaId).orElseThrow(MediaUploadService::notFound);
        authorizeRead(current, accountId);
        validateReadableState(current);
        throw new ApiException(HttpStatus.GONE, "LOCAL_MEDIA_REQUIRES_AUTHENTICATED_CONTENT", "Hãy tải media qua content API có xác thực.");
    }

    private void validateReadableState(Media current) {
        requireCaptureAvailable(current);
        if (!"LOCAL_VPS".equals(current.getStorageProvider()))
            throw new ApiException(HttpStatus.GONE, "LEGACY_MEDIA_UNAVAILABLE", "Media lịch sử chưa được chuyển sang VPS storage.");
        if (!"AVAILABLE".equals(current.getUploadStatus()) || current.getObjectKey() == null)
            throw new ApiException(HttpStatus.NOT_FOUND, "MEDIA_NOT_AVAILABLE", "Media chưa sẵn sàng.");
    }

    private void requireCaptureAvailable(Media current) {
        // A newly reserved capture has no provider yet; it is not legacy media.
        if(current.getCaptureRequest()!=null && !"AVAILABLE".equals(current.getUploadStatus()))
            throw new ApiException(HttpStatus.NOT_FOUND,"MEDIA_NOT_AVAILABLE","Media chưa sẵn sàng.");
    }

    private void authorizeRead(Media current, Long accountId) {
        if(current.getCaptureRequest()!=null) {
            policies.require(accountId,house(current),com.hsmibot.house.service.HousePolicyService.Permission.MEDIA);
            return;
        }
        if(current.getMissionEvent()==null && current.getAlert()==null) {
            Long houseId=liveEvents==null?null:liveEvents.findFirstByMediaId(current.getMediaId()).map(e->e.getHouseId()).orElse(null);
            if(houseId==null && liveFireEvents!=null) {
                houseId=liveFireEvents.findFirstByAnyLinkedMediaId(current.getMediaId()).map(e->e.getHouseId()).orElse(null);
            }
            if(houseId==null)throw notFound();
            policies.require(accountId,houseId,com.hsmibot.house.service.HousePolicyService.Permission.MEDIA);
            return;
        }
        boolean allowed = current.getAlert() != null && alerts.findAccessible(current.getAlert().getAlertId(), accountId).isPresent();
        if (current.getMissionEvent() != null) allowed |= events.existsAccessible(current.getMissionEvent().getMissionEventId(), accountId);
        if (!allowed) throw notFound();
        policies.require(accountId, house(current), com.hsmibot.house.service.HousePolicyService.Permission.MEDIA);
    }

    private Media begin(Media m, Long robotId, Association association, String contentType, long size) {
        m.setMimeType(contentType); m.setFileSize(size);
        if (m.getCapturedAt() == null) m.setCapturedAt(LocalDateTime.now(ZoneOffset.UTC));
        String extension = EXTENSIONS.get(contentType);
        if (extension != null && m.getFileName() != null && !m.getFileName().endsWith(extension))
            m.setFileName(m.getFileName().replaceFirst("\\.[A-Za-z0-9]+$", "") + extension);
        if (m.getObjectKey() == null || !m.getObjectKey().startsWith("media/house-")) {
            String reference = association.alertId() != null ? "alert-" + association.alertId() : "event-" + association.eventId();
            m.setObjectKey("media/house-" + association.houseId() + "/robot-" + robotId + "/" + reference
                    + "/media-" + m.getMediaId() + "/" + safeName(m.getFileName()));
        }
        m.setUploadStatus("UPLOADING"); m.setUploadError(null);
        m.setUploadAttempt((m.getUploadAttempt() == null ? 0 : m.getUploadAttempt()) + 1);
        m.setLastUploadAttemptAt(LocalDateTime.now(ZoneOffset.UTC));
        return media.save(m);
    }

    private Media complete(Media m, MediaStorage.StoredObject stored) {
        m.setObjectKey(stored.objectKey()); m.setFilePath(stored.objectKey()); m.setStorageUrl(null);
        m.setMimeType(stored.contentType()); m.setFileSize(stored.size()); m.setStorageProvider("LOCAL_VPS");
        m.setStorageSha256(stored.sha256()); m.setStorageSizeBytes(stored.size()); m.setStorageMigratedAt(null);
        m.setUploadStatus("AVAILABLE"); m.setUploadError(null); m.setUploadedAt(LocalDateTime.now(ZoneOffset.UTC));
        m.setDeletedAt(null); MediaRetentionPolicy.refresh(m);
        return media.save(m);
    }

    private void markFailed(Media m) { m.setUploadStatus("FAILED"); m.setUploadError("Storage upload failed"); media.save(m); }

    private Association validateAssociation(Media m, Long robotId) {
        if(m.getCaptureRequest()!=null)throw new ApiException(HttpStatus.CONFLICT,"CAPTURE_REQUIRES_DURABLE_UPLOAD","Use the admitted Gateway HTTP upload endpoint.");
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
        if(m.getCaptureRequest()!=null)return m.getCaptureRequest().getHouse().getHouseId();
        if (m.getAlert() != null && m.getAlert().getHouse() != null) {
            var alert=m.getAlert(); var direct=m.getMissionEvent(); var linked=alert.getMissionEvent();
            if(direct!=null && linked!=null && !Objects.equals(direct.getMissionEventId(),linked.getMissionEventId()))throw notFound();
            var event=direct!=null?direct:linked;
            if(event!=null) {
                Robot eventRobot=event.getRobot()!=null?event.getRobot():event.getMission()==null?null:event.getMission().getRobot();
                if(eventRobot==null || eventRobot.getHouse()==null || !Objects.equals(alert.getHouse().getHouseId(),eventRobot.getHouse().getHouseId()))throw notFound();
            }
            return alert.getHouse().getHouseId();
        }
        var event = m.getMissionEvent() != null ? m.getMissionEvent() : m.getAlert() == null ? null : m.getAlert().getMissionEvent();
        Robot robot = event == null ? null : event.getRobot() != null ? event.getRobot() : event.getMission() == null ? null : event.getMission().getRobot();
        if (robot == null || robot.getHouse() == null) throw notFound();
        return robot.getHouse().getHouseId();
    }

    private void validateFile(Media m, MultipartFile file) {
        if (file == null || file.isEmpty() || file.getSize() > maxSize)
            throw new ApiException(HttpStatus.BAD_REQUEST, "MEDIA_FILE_INVALID", "File rỗng hoặc vượt giới hạn kích thước.");
        String type = file.getContentType() == null ? "" : file.getContentType().toLowerCase(Locale.ROOT);
        Set<String> accepted = "VIDEO".equalsIgnoreCase(m.getMediaType()) ? VIDEO_TYPES : IMAGE_TYPES;
        if (!accepted.contains(type)) throw new ApiException(HttpStatus.BAD_REQUEST, "MEDIA_TYPE_MISMATCH", "MIME type không phù hợp với mediaType.");
    }
    private static String contentType(MultipartFile file) { return file.getContentType() == null ? "" : file.getContentType().toLowerCase(Locale.ROOT); }
    private static String safeName(String name) { String value = name == null ? "file" : name.replaceAll("[^A-Za-z0-9._-]", "_"); return value.length() > 120 ? value.substring(value.length() - 120) : value; }
    private static ResourceNotFoundException notFound() { return new ResourceNotFoundException("Media not found"); }
    private static void requireNoTransaction() { if (TransactionSynchronizationManager.isActualTransactionActive()) throw new IllegalStateException("Media mutex must be acquired before starting a transaction"); }
    private record UploadResult(MediaResponse response, ApiException error) {}
    public record ReadableMeta(String contentType, Long size) {}
    public record Download(InputStream stream, String contentType, Long size, String sha256) {
        public Download(InputStream stream, String contentType, Long size) {
            this(stream, contentType, size, null);
        }
    }
    private record Association(Long houseId, Long alertId, Long eventId) {}
}
