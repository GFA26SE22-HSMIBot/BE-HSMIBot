package com.hsmibot.media.service;

import com.hsmibot.alert.repository.AlertRepository;
import com.hsmibot.alert.service.AlertService.ResourceNotFoundException;
import com.hsmibot.media.api.*;
import com.hsmibot.media.entity.Media;
import com.hsmibot.media.repository.MediaRepository;
import com.hsmibot.media.repository.MediaUploadIntentRepository;
import com.hsmibot.media.repository.MediaStorageOperationRepository;
import com.hsmibot.media.repository.MediaStorageOperationTransitions;
import com.hsmibot.mission.entity.MissionEvent;
import com.hsmibot.mission.repository.MissionEventRepository;
import jakarta.validation.Valid;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.io.IOException;
import java.io.UncheckedIOException;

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
    private final MediaStorageOperationTransitions transitions;
    private final JdbcTemplate jdbc;
    private final com.hsmibot.face.live.repository.LiveRecognitionEventRepository liveEvents;
    private final com.hsmibot.fire.live.repository.LiveFireEventRepository liveFireEvents;
    private final com.hsmibot.alert.repository.AlertEvidenceRepository alertEvidence;
    private final TransactionTemplate write;
    public MediaService(MediaRepository media, AlertRepository alerts, MissionEventRepository events,
                        com.hsmibot.house.service.HouseAccess access, com.hsmibot.house.service.HousePolicyService policies,
                        MediaStorage storage, MediaOperationLock operationLock, PlatformTransactionManager manager,
                        MediaUploadIntentRepository intents, MediaStorageOperationRepository operations,
                        MediaStorageOperationTransitions transitions, JdbcTemplate jdbc) {
        this(media,alerts,events,access,policies,storage,operationLock,manager,intents,operations,transitions,jdbc,null,null,null);
    }
    @org.springframework.beans.factory.annotation.Autowired
    public MediaService(MediaRepository media, AlertRepository alerts, MissionEventRepository events,
                        com.hsmibot.house.service.HouseAccess access, com.hsmibot.house.service.HousePolicyService policies,
                        MediaStorage storage, MediaOperationLock operationLock, PlatformTransactionManager manager,
                        MediaUploadIntentRepository intents, MediaStorageOperationRepository operations,
                        MediaStorageOperationTransitions transitions, JdbcTemplate jdbc,
                        com.hsmibot.face.live.repository.LiveRecognitionEventRepository liveEvents,
                        com.hsmibot.fire.live.repository.LiveFireEventRepository liveFireEvents,
                        com.hsmibot.alert.repository.AlertEvidenceRepository alertEvidence) {
        this.media=media;this.alerts=alerts;this.events=events;this.access=access;this.policies=policies;
        this.storage=storage;this.operationLock=operationLock;
        this.write=new TransactionTemplate(manager);this.intents=intents;this.operations=operations;
        this.transitions=transitions;this.jdbc=jdbc;
        this.liveEvents=liveEvents;
        this.liveFireEvents=liveFireEvents;
        this.alertEvidence=alertEvidence;
    }

    private record DeletePlan(long mediaId, UUID operationId, long generation, UUID attemptToken,
                              String contentType, MediaStorage.DeleteEvidence evidence) {}
    private Long house(Long eventId){return events.findById(eventId).orElseThrow(()->new ResourceNotFoundException("Mission event not found")).getMission().getRobot().getHouse().getHouseId();}
    private Long alertHouse(Long alertId){
        var a=alerts.findById(alertId).orElseThrow(()->new ResourceNotFoundException("Alert not found"));
        if(a.getMissionEvent()!=null){
            Long eventHouse=house(a.getMissionEvent().getMissionEventId());
            if(a.getHouse()!=null && !Objects.equals(a.getHouse().getHouseId(),eventHouse))
                throw com.hsmibot.house.service.HouseAccess.error(409,"MEDIA_HOUSE_UNRESOLVED","Không xác định được House của media.");
            return eventHouse;
        }
        if(a.getZone()!=null&&a.getZone().getMap()!=null)return a.getZone().getMap().getHouse().getHouseId();
        if("PERSON_DETECTED".equals(a.getAlertType()) && a.getHouse()!=null)return a.getHouse().getHouseId();
        throw com.hsmibot.house.service.HouseAccess.error(409,"MEDIA_HOUSE_UNRESOLVED","Không xác định được House của media.");
    }
    private void read(Long id,Long hid){policies.require(id,hid,com.hsmibot.house.service.HousePolicyService.Permission.MEDIA);}
    private Long owningHouse(Media m){
        if(m.getCaptureRequest()!=null)return m.getCaptureRequest().getHouse().getHouseId();
        if(m.getMissionEvent()!=null)return house(m.getMissionEvent().getMissionEventId());
        if(m.getAlert()!=null)return alertHouse(m.getAlert().getAlertId());
        if(liveEvents!=null) {
            var house=liveEvents.findFirstByMediaId(m.getMediaId()).map(e->e.getHouseId()).orElse(null);
            if(house!=null)return house;
        }
        if(liveFireEvents!=null) {
            var house=liveFireEvents.findFirstByAnyLinkedMediaId(m.getMediaId()).map(e->e.getHouseId()).orElse(null);
            if(house!=null)return house;
        }
        throw new ResourceNotFoundException("Media not found");
    }

    @Transactional(readOnly=true) public List<MediaResponse> byAlert(Long accountId, Long alertId) {
        read(accountId, alertHouse(alertId));
        // Phase-1 live alerts link media via alert_evidence (not media.alert_id FK).
        java.util.LinkedHashMap<Long, MediaResponse> byId = new java.util.LinkedHashMap<>();
        for (Media m : media.findByAlertAlertId(alertId)) {
            byId.put(m.getMediaId(), MediaResponse.from(m));
        }
        if (alertEvidence != null) {
            for (var link : alertEvidence.findByAlertAlertIdOrderBySortOrderAsc(alertId)) {
                if (link.getMedia() == null) continue;
                Long id = link.getMedia().getMediaId();
                byId.putIfAbsent(id, MediaResponse.from(link.getMedia()));
            }
        }
        return List.copyOf(byId.values());
    }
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
        try {
            operationLock.withLock(id, () -> {
                DeletePlan plan=write.execute(status->prepareDelete(accountId,id,DeleteMode.USER,LocalDateTime.now(ZoneOffset.UTC)));
            if(plan!=null){awaitReaders(id);completeDelete(plan);}
                return null;
            });
        } catch(UncheckedIOException e) {
            throw com.hsmibot.house.service.HouseAccess.error(503,"MEDIA_STORAGE_UNAVAILABLE","Media chưa thể xóa; hãy thử lại.");
        }
    }
    public Boolean deleteForRetention(Long id,LocalDateTime now) {
        return deleteWithPreparedPlan(id, now, DeleteMode.MEDIA_RETENTION);
    }

    /**
     * Removes media that became unreferenced after alert retention deleted its only alert links.
     * Storage unlink runs outside the caller DB transaction (this method acquires its own). Failures
     * record {@code cleanup_attempted_at} and return false for a later retry.
     */
    public Boolean deleteOrphanAfterAlertCleanup(Long id, LocalDateTime now) {
        return deleteWithPreparedPlan(id, now, DeleteMode.ALERT_ORPHAN);
    }

    private Boolean deleteWithPreparedPlan(Long id, LocalDateTime now, DeleteMode mode) {
        if(TransactionSynchronizationManager.isActualTransactionActive())
            throw new IllegalStateException("Retention must acquire its mutex before starting transactions");
        try {
            return operationLock.withLock(id,()->{
                DeletePlan plan=write.execute(status->prepareDelete(null,id,mode,now));
                if(plan==null)return null;
                try {
                    awaitReaders(id);
                    completeDelete(plan);
                    return true;
                } catch(UncheckedIOException e) {
                    write.executeWithoutResult(status->media.lockById(id).ifPresent(m->m.setCleanupAttemptedAt(now)));
                    return false;
                } catch(com.hsmibot.common.api.ApiException e) {
                    write.executeWithoutResult(status->media.lockById(id).ifPresent(m->m.setCleanupAttemptedAt(now)));
                    return false;
                }
            });
        } catch(UncheckedIOException e) {
            write.executeWithoutResult(status->media.lockById(id).ifPresent(m->m.setCleanupAttemptedAt(now)));
            return false;
        } catch(com.hsmibot.common.api.ApiException e) {
            write.executeWithoutResult(status->media.lockById(id).ifPresent(m->m.setCleanupAttemptedAt(now)));
            return false;
        }
    }

    private void awaitReaders(long id) {
        if (!operationLock.awaitStreamsClosed(id, 30000))
            throw com.hsmibot.house.service.HouseAccess.error(409,"MEDIA_STREAM_IN_USE","Media đang được tải; vui lòng thử lại.");
    }

    private enum DeleteMode { USER, MEDIA_RETENTION, ALERT_ORPHAN }

    private DeletePlan prepareDelete(Long accountId,Long id,DeleteMode mode,LocalDateTime now) {
        Media m=media.lockById(id).orElseThrow(()->new ResourceNotFoundException("Media not found"));
        if(mode == DeleteMode.MEDIA_RETENTION) {
            boolean live=(liveEvents!=null && liveEvents.findFirstByMediaId(id).isPresent())
                    || (liveFireEvents!=null && liveFireEvents.findFirstByAnyLinkedMediaId(id).isPresent());
            boolean linked=alertEvidence!=null && alertEvidence.countByMediaMediaId(id)>0;
            if(!MediaRetentionCleanup.eligible(m,now,live,linked))return null;
        } else if(mode == DeleteMode.ALERT_ORPHAN) {
            if(m.isPinned())return null;
            boolean live=(liveEvents!=null && liveEvents.findFirstByMediaId(id).isPresent())
                    || (liveFireEvents!=null && liveFireEvents.findFirstByAnyLinkedMediaId(id).isPresent());
            boolean linked=alertEvidence!=null && alertEvidence.countByMediaMediaId(id)>0;
            if(live || linked || m.getAlert()!=null)return null;
        } else {
            Long hid=owningHouse(m);
            access.owner(accountId,hid);
        }
        var intent=intents.lockByMediaId(id).orElse(null);
        if(intent!=null && !"FINALIZED".equals(intent.getStatus()))
            throw com.hsmibot.house.service.HouseAccess.error(409,"MEDIA_OPERATION_PENDING","Media đang được xử lý; chưa thể xóa.");
        var existingOperations=operations.lockByMediaId(id);
        if("DELETED".equals(m.getUploadStatus()))return null;
        var pendingDelete=jdbc.queryForList("""
                SELECT operation_id,generation,attempt_token,object_key,expected_size,expected_sha256,
                       device_id,inode,mount_identity,content_type
                FROM media_storage_operation
                WHERE media_id=? AND operation_type='DELETE' AND status='DELETE_PREPARED'
                ORDER BY generation DESC LIMIT 1 FOR UPDATE
                """,id);
        if(!pendingDelete.isEmpty())return deletePlan(id,pendingDelete.get(0));
        if(existingOperations.stream().anyMatch(op -> !"FINALIZED".equals(op.getStatus()) && !"ABORTED".equals(op.getStatus())))
            throw com.hsmibot.house.service.HouseAccess.error(409,"MEDIA_OPERATION_PENDING","Media đang được xử lý; chưa thể xóa.");
        if ("AVAILABLE".equals(m.getUploadStatus()) && !"LOCAL_VPS".equals(m.getStorageProvider()))
            throw com.hsmibot.house.service.HouseAccess.error(410,"LEGACY_MEDIA_UNAVAILABLE","Media lịch sử chưa được chuyển sang VPS storage.");
        if(!"AVAILABLE".equals(m.getUploadStatus()) && !"MISSING".equals(m.getUploadStatus())) {
            m.setUploadStatus("DELETED");m.setDeletedAt(now);m.setStorageUrl(null);m.setUploadError(null);
            if(alertEvidence!=null)alertEvidence.deleteByMediaMediaId(id);
            return null;
        }
        String key=m.getObjectKey();
        long size=Objects.requireNonNullElse(m.getStorageSizeBytes(),m.getFileSize());
        String sha=m.getStorageSha256();
        if(key==null || sha==null || size<0 || m.getMimeType()==null)
            throw com.hsmibot.house.service.HouseAccess.error(409,"MEDIA_DELETE_UNVERIFIED","Không đủ bằng chứng để xóa Media an toàn.");
        Integer uploadEvidence=jdbc.queryForObject("""
                SELECT count(*) FROM media_storage_operation o JOIN media_quota_reservation r ON r.operation_id=o.operation_id
                WHERE o.media_id=? AND o.operation_type='UPLOAD' AND o.status='FINALIZED'
                  AND o.accounting_status='APPLIED'
                """,Integer.class,id);
        if(uploadEvidence==null || uploadEvidence==0)
            throw com.hsmibot.house.service.HouseAccess.error(409,"MEDIA_DELETE_UNVERIFIED","Media chưa có accounting upload đã xác nhận.");

        MediaStorage.DeleteEvidence evidence;
        try {
            if(storage.exists(key))evidence=storage.inspectForDelete(key,m.getMimeType());
            else evidence=new MediaStorage.DeleteEvidence(
                    new MediaStorage.StoredObject(key,m.getMimeType(),size,sha),0,0,"missing");
        } catch(IOException e) {
            throw new UncheckedIOException(e);
        }
        var object=evidence.object();
        if(object==null || !key.equals(object.objectKey()) || !m.getMimeType().equals(object.contentType()) ||
                size!=object.size() || !sha.equals(object.sha256()) || evidence.deviceId()<0 || evidence.inode()<0 ||
                evidence.mountIdentity()==null || evidence.mountIdentity().isBlank() || evidence.mountIdentity().length()>256)
            throw com.hsmibot.house.service.HouseAccess.error(409,"MEDIA_DELETE_EVIDENCE_MISMATCH","Media trên Storage khác với metadata đã lưu.");
        Long previous=jdbc.queryForObject("SELECT coalesce(max(generation),0) FROM media_storage_operation WHERE media_id=?",Long.class,id);
        long generation=Math.addExact(Objects.requireNonNull(previous),1L);
        UUID operation=UUID.randomUUID(),token=UUID.randomUUID();
        jdbc.update("""
                INSERT INTO media_storage_operation(operation_id,media_id,generation,attempt_token,operation_type,
                    object_key,status,expected_size,expected_sha256,content_type,device_id,inode,mount_identity,created_at,updated_at)
                VALUES (?,?,?,?,'DELETE',?,'DELETE_PREPARED',?,?,?,?,?,?,?,?)
                """,operation,id,generation,token,key,size,sha,m.getMimeType(),evidence.deviceId(),evidence.inode(),
                evidence.mountIdentity(),now,now);
        return new DeletePlan(id,operation,generation,token,m.getMimeType(),evidence);
    }

    private DeletePlan deletePlan(long mediaId,java.util.Map<String,Object> row) {
        var object=new MediaStorage.StoredObject((String)row.get("object_key"),(String)row.get("content_type"),
                ((Number)row.get("expected_size")).longValue(),(String)row.get("expected_sha256"));
        MediaStorage.DeleteEvidence evidence=new MediaStorage.DeleteEvidence(object,
                ((Number)row.get("device_id")).longValue(),((Number)row.get("inode")).longValue(),
                (String)row.get("mount_identity"));
        return new DeletePlan(mediaId,(UUID)row.get("operation_id"),((Number)row.get("generation")).longValue(),
                (UUID)row.get("attempt_token"),object.contentType(),evidence);
    }

    private void completeDelete(DeletePlan plan) {
        var expected=plan.evidence();
        String type=plan.contentType();
        var expectedObject=new MediaStorage.StoredObject(expected.object().objectKey(),type,
                expected.object().size(),expected.object().sha256());
        try {
            if(storage.exists(expectedObject.objectKey())) {
                var current=storage.inspectForDelete(expectedObject.objectKey(),type);
                if(!expectedObject.equals(current.object()) || expected.deviceId()!=current.deviceId() ||
                        expected.inode()!=current.inode() || !expected.mountIdentity().equals(current.mountIdentity())) {
                    markDeleteConflict(plan);
                    throw com.hsmibot.house.service.HouseAccess.error(409,"MEDIA_DELETE_EVIDENCE_MISMATCH","Media trên Storage đã thay đổi.");
                }
                storage.delete(expectedObject.objectKey());
            }
            if(storage.exists(expectedObject.objectKey()))throw new IOException("Media object remains after unlink");
        } catch(IOException e) {
            throw new UncheckedIOException(e);
        }
        var confirmed=new MediaStorage.DeleteEvidence(expectedObject,expected.deviceId(),expected.inode(),expected.mountIdentity());
        Boolean finalized=write.execute(status->{
            boolean done=transitions.finalizeDelete(plan.mediaId(),plan.operationId(),plan.generation(),
                    plan.attemptToken(),confirmed,LocalDateTime.now(ZoneOffset.UTC));
            if(done && alertEvidence!=null)alertEvidence.deleteByMediaMediaId(plan.mediaId());
            return done;
        });
        if(!Boolean.TRUE.equals(finalized))
            throw com.hsmibot.house.service.HouseAccess.error(409,"MEDIA_DELETE_FINALIZATION_PENDING","Media deletion is awaiting recovery.");
    }

    private void markDeleteConflict(DeletePlan plan) {
        write.executeWithoutResult(status->transitions.markDeleteConflict(plan.mediaId(),plan.operationId(),
                plan.generation(),plan.attemptToken(),LocalDateTime.now(ZoneOffset.UTC)));
    }
    /** OWNER keeps (pins) or releases media; pinned media is never removed by retention. Waits on the row lock of a running cleanup. */
    public MediaResponse pin(Long accountId, Long id, boolean pinned) {
        requireNoTransaction();
        return operationLock.withLock(id, () -> write.execute(status -> pinLocked(accountId, id, pinned)));
    }
    private MediaResponse pinLocked(Long accountId, Long id, boolean pinned) {
        Media m=media.lockById(id).orElseThrow(()->new ResourceNotFoundException("Media not found"));
        Long hid=owningHouse(m);
        access.owner(accountId,hid);
        if("DELETED".equals(m.getUploadStatus()))throw com.hsmibot.house.service.HouseAccess.error(409,"MEDIA_DELETED","Media đã bị xóa.");
        m.setPinned(pinned); return MediaResponse.from(m);
    }
    public MediaResponse uploadStatus(Long accountId, Long id, MediaUploadStatusRequest req) {
        requireNoTransaction();
        return operationLock.withLock(id, () -> write.execute(status -> uploadStatusLocked(accountId, id, req)));
    }
    private MediaResponse uploadStatusLocked(Long accountId, Long id, MediaUploadStatusRequest req) {
        Media captured=media.lockById(id).orElseThrow(()->new ResourceNotFoundException("Media not found"));
        if(captured.getCaptureRequest()!=null) {
            read(accountId,owningHouse(captured));
            throw com.hsmibot.house.service.HouseAccess.error(409,"CAPTURE_STATUS_MANAGED","Use capture result and durable upload APIs.");
        }
        Media m=captured; boolean allowed=m.getAlert()!=null&&alerts.findAccessible(m.getAlert().getAlertId(),accountId).isPresent(); if(m.getMissionEvent()!=null) allowed|=events.existsAccessible(m.getMissionEvent().getMissionEventId(),accountId); if(!allowed) throw new ResourceNotFoundException("Media not found");
        String next=req.status().toUpperCase(); if(!java.util.Set.of("PENDING","UPLOADING","FAILED").contains(next)) throw new IllegalArgumentException("This endpoint cannot set AVAILABLE, MISSING or DELETED"); String current=m.getUploadStatus()==null?"PENDING":m.getUploadStatus(); if(!java.util.Set.of("PENDING","UPLOADING","FAILED").contains(current)||(!next.equals(current)&&!"PENDING".equals(next)&&!("UPLOADING".equals(current)&&"FAILED".equals(next)))) throw new IllegalArgumentException("Invalid upload status transition"); m.setUploadStatus(next); m.setUploadError(req.error()); return MediaResponse.from(media.save(m));
    }
    private static void requireNoTransaction() { if (TransactionSynchronizationManager.isActualTransactionActive()) throw new IllegalStateException("Media mutex must be acquired before starting a transaction"); }
}
