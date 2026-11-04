package com.hsmibot.media.service;

import com.hsmibot.alert.repository.AlertRepository;
import com.hsmibot.alert.service.AlertService.ResourceNotFoundException;
import com.hsmibot.media.api.*;
import com.hsmibot.media.entity.Media;
import com.hsmibot.media.repository.MediaRepository;
import com.hsmibot.media.repository.MediaUploadIntentRepository;
import com.hsmibot.media.repository.MediaStorageOperationRepository;
import com.hsmibot.mission.entity.MissionEvent;
import com.hsmibot.mission.repository.MissionEventRepository;
import jakarta.validation.Valid;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import java.time.LocalDateTime;
import java.util.List;

@Service
public class MediaService {
    private static final java.util.Set<String> TYPES = java.util.Set.of("IMAGE", "VIDEO");
    private final MediaRepository media; private final AlertRepository alerts; private final MissionEventRepository events;
    private final com.hsmibot.house.service.HouseAccess access;
    private final com.hsmibot.house.service.HousePolicyService policies;
    private final MediaStorage storage;
    private final MediaOperationLock operationLock;
    private final MediaUploadIntentRepository intents;
    private final MediaStorageOperationRepository operations;
    private final TransactionTemplate write;
    public MediaService(MediaRepository media, AlertRepository alerts, MissionEventRepository events, com.hsmibot.house.service.HouseAccess access, com.hsmibot.house.service.HousePolicyService policies, MediaStorage storage, MediaOperationLock operationLock, PlatformTransactionManager manager, MediaUploadIntentRepository intents, MediaStorageOperationRepository operations) { this.media = media; this.alerts = alerts; this.events = events;this.access=access;this.policies=policies;this.storage=storage;this.operationLock=operationLock;this.write=new TransactionTemplate(manager);this.intents=intents;this.operations=operations; }
    private Long house(Long eventId){return events.findById(eventId).orElseThrow(()->new ResourceNotFoundException("Mission event not found")).getMission().getRobot().getHouse().getHouseId();}
    private Long alertHouse(Long alertId){
        var a=alerts.findById(alertId).orElseThrow(()->new ResourceNotFoundException("Alert not found"));
        if(a.getMissionEvent()!=null)return house(a.getMissionEvent().getMissionEventId());
        if(a.getZone()!=null&&a.getZone().getMap()!=null)return a.getZone().getMap().getHouse().getHouseId();
        throw com.hsmibot.house.service.HouseAccess.error(409,"MEDIA_HOUSE_UNRESOLVED","Không xác định được House của media.");
    }
    private void read(Long id,Long hid){policies.require(id,hid,com.hsmibot.house.service.HousePolicyService.Permission.MEDIA);}

    @Transactional(readOnly=true) public List<MediaResponse> byAlert(Long accountId, Long alertId) { read(accountId,alertHouse(alertId)); return media.findByAlertAlertId(alertId).stream().map(MediaResponse::from).toList(); }
    @Transactional(readOnly=true) public List<MediaResponse> byEvent(Long accountId, Long eventId) {
        read(accountId,house(eventId));
        return media.findByEventForAccount(eventId, accountId).stream().map(MediaResponse::from).toList();
    }
    @Transactional public MediaResponse create(Long accountId, @Valid MediaRequest req) {
        access.account(accountId);
        if (req.filePath() != null && !req.filePath().isBlank()) throw new IllegalArgumentException("filePath is assigned by the Backend after upload");
        if (!TYPES.contains(req.mediaType().toUpperCase())) throw new IllegalArgumentException("mediaType must be IMAGE or VIDEO");
        if ((req.alertId() == null) == (req.missionEventId() == null)) throw new IllegalArgumentException("Exactly one alertId or missionEventId is required");
        Media m = new Media(); m.setMediaType(req.mediaType().toUpperCase()); m.setFileName(req.fileName()); m.setMimeType(req.mimeType()); m.setFileSize(req.fileSize()); m.setThumbnailPath(null); m.setDuration(req.duration()); m.setCreatedAt(LocalDateTime.now()); m.setUploadStatus("PENDING"); m.setMediaSource(MediaRetentionPolicy.USER_REQUEST);
        if (req.alertId() != null) {
            access.owner(accountId,alertHouse(req.alertId()));
            var a = alerts.findById(req.alertId()).orElseThrow();
            m.setAlert(a);
        }
        if (req.missionEventId() != null) {
            access.owner(accountId,house(req.missionEventId()));
            MissionEvent e = new MissionEvent(); e.setMissionEventId(req.missionEventId()); m.setMissionEvent(e);
        }
        return MediaResponse.from(media.save(m));
    }
    public void delete(Long accountId, Long id) {
        if (TransactionSynchronizationManager.isActualTransactionActive()) throw new IllegalStateException("Media delete must acquire its mutex before starting a transaction");
        operationLock.withLock(id, () -> { write.executeWithoutResult(status -> deleteLocked(accountId, id)); return null; });
    }
    private void deleteLocked(Long accountId, Long id) {
        Media m=media.lockById(id).orElseThrow(()->new ResourceNotFoundException("Media not found"));
        Long hid=m.getMissionEvent()!=null?house(m.getMissionEvent().getMissionEventId()):alertHouse(m.getAlert().getAlertId());
        access.owner(accountId,hid);
        var intent=intents.lockByMediaId(id).orElse(null);
        if(intent!=null && !"FINALIZED".equals(intent.getStatus()))
            throw com.hsmibot.house.service.HouseAccess.error(409,"MEDIA_OPERATION_PENDING","Media đang được xử lý; chưa thể xóa.");
        if(operations.lockByMediaId(id).stream().anyMatch(op -> !"FINALIZED".equals(op.getStatus()) && !"ABORTED".equals(op.getStatus())))
            throw com.hsmibot.house.service.HouseAccess.error(409,"MEDIA_OPERATION_PENDING","Media đang được xử lý; chưa thể xóa.");
        if ("DELETED".equals(m.getUploadStatus())) return;
        if ("AVAILABLE".equals(m.getUploadStatus()) && !"LOCAL_VPS".equals(m.getStorageProvider()))
            throw com.hsmibot.house.service.HouseAccess.error(410,"LEGACY_MEDIA_UNAVAILABLE","Media lịch sử chưa được chuyển sang VPS storage.");
        if (m.getObjectKey()!=null && "AVAILABLE".equals(m.getUploadStatus())) try { storage.delete(m.getObjectKey()); }
        catch (java.io.IOException e) { throw com.hsmibot.house.service.HouseAccess.error(503,"MEDIA_STORAGE_UNAVAILABLE","Media chưa thể xóa; hãy thử lại."); }
        m.setUploadStatus("DELETED"); m.setDeletedAt(LocalDateTime.now()); m.setStorageUrl(null); m.setUploadError(null);
        media.save(m);
    }
    /** OWNER keeps (pins) or releases media; pinned media is never removed by retention. Waits on the row lock of a running cleanup. */
    public MediaResponse pin(Long accountId, Long id, boolean pinned) {
        requireNoTransaction();
        return operationLock.withLock(id, () -> write.execute(status -> pinLocked(accountId, id, pinned)));
    }
    private MediaResponse pinLocked(Long accountId, Long id, boolean pinned) {
        Media m=media.lockById(id).orElseThrow(()->new ResourceNotFoundException("Media not found"));
        Long hid=m.getMissionEvent()!=null?house(m.getMissionEvent().getMissionEventId()):alertHouse(m.getAlert().getAlertId());
        access.owner(accountId,hid);
        if("DELETED".equals(m.getUploadStatus()))throw com.hsmibot.house.service.HouseAccess.error(409,"MEDIA_DELETED","Media đã bị xóa.");
        m.setPinned(pinned); return MediaResponse.from(m);
    }
    public MediaResponse uploadStatus(Long accountId, Long id, MediaUploadStatusRequest req) {
        requireNoTransaction();
        return operationLock.withLock(id, () -> write.execute(status -> uploadStatusLocked(accountId, id, req)));
    }
    private MediaResponse uploadStatusLocked(Long accountId, Long id, MediaUploadStatusRequest req) {
        Media m=media.lockById(id).orElseThrow(()->new ResourceNotFoundException("Media not found")); boolean allowed=m.getAlert()!=null&&alerts.findAccessible(m.getAlert().getAlertId(),accountId).isPresent(); if(m.getMissionEvent()!=null) allowed|=events.existsAccessible(m.getMissionEvent().getMissionEventId(),accountId); if(!allowed) throw new ResourceNotFoundException("Media not found");
        String next=req.status().toUpperCase(); if(!java.util.Set.of("PENDING","UPLOADING","FAILED").contains(next)) throw new IllegalArgumentException("This endpoint cannot set AVAILABLE, MISSING or DELETED"); String current=m.getUploadStatus()==null?"PENDING":m.getUploadStatus(); if(!java.util.Set.of("PENDING","UPLOADING","FAILED").contains(current)||(!next.equals(current)&&!"PENDING".equals(next)&&!("UPLOADING".equals(current)&&"FAILED".equals(next)))) throw new IllegalArgumentException("Invalid upload status transition"); m.setUploadStatus(next); m.setUploadError(req.error()); return MediaResponse.from(media.save(m));
    }
    private static void requireNoTransaction() { if (TransactionSynchronizationManager.isActualTransactionActive()) throw new IllegalStateException("Media mutex must be acquired before starting a transaction"); }
}
