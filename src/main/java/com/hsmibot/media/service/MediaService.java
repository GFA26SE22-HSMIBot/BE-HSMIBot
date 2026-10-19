package com.hsmibot.media.service;

import com.hsmibot.alert.repository.AlertRepository;
import com.hsmibot.alert.service.AlertService.ResourceNotFoundException;
import com.hsmibot.media.api.*;
import com.hsmibot.media.entity.Media;
import com.hsmibot.media.repository.MediaRepository;
import com.hsmibot.mission.entity.MissionEvent;
import com.hsmibot.mission.repository.MissionEventRepository;
import jakarta.validation.Valid;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.time.LocalDateTime;
import java.util.List;

@Service
public class MediaService {
    private static final java.util.Set<String> TYPES = java.util.Set.of("IMAGE", "VIDEO");
    private final MediaRepository media; private final AlertRepository alerts; private final MissionEventRepository events;
    public MediaService(MediaRepository media, AlertRepository alerts, MissionEventRepository events) { this.media = media; this.alerts = alerts; this.events = events; }
    @Transactional(readOnly=true) public List<MediaResponse> byAlert(Long accountId, Long alertId) { alerts.findAccessible(alertId, accountId).orElseThrow(() -> new ResourceNotFoundException("Alert not found")); return media.findByAlertAlertId(alertId).stream().map(MediaResponse::from).toList(); }
    @Transactional(readOnly=true) public List<MediaResponse> byEvent(Long accountId, Long eventId) {
        if (!events.existsAccessible(eventId, accountId)) throw new ResourceNotFoundException("Mission event not found");
        return media.findByEventForAccount(eventId, accountId).stream().map(MediaResponse::from).toList();
    }
    @Transactional public MediaResponse create(Long accountId, @Valid MediaRequest req) {
        if (!TYPES.contains(req.mediaType().toUpperCase())) throw new IllegalArgumentException("mediaType must be IMAGE or VIDEO");
        if ((req.alertId() == null) == (req.missionEventId() == null)) throw new IllegalArgumentException("Exactly one alertId or missionEventId is required");
        Media m = new Media(); m.setMediaType(req.mediaType().toUpperCase()); m.setFileName(req.fileName()); m.setMimeType(req.mimeType()); m.setFileSize(req.fileSize()); m.setFilePath(req.filePath()); m.setThumbnailPath(req.thumbnailPath()); m.setDuration(req.duration()); m.setCreatedAt(LocalDateTime.now()); m.setUploadStatus("PENDING");
        if (req.alertId() != null) {
            var a = alerts.findAccessible(req.alertId(), accountId).orElseThrow(() -> new ResourceNotFoundException("Alert not found"));
            if (req.filePath() != null && media.existsByAlertAlertIdAndFilePath(req.alertId(), req.filePath())) throw new IllegalArgumentException("Duplicate media reference");
            m.setAlert(a);
        }
        if (req.missionEventId() != null) {
            if (!events.existsAccessible(req.missionEventId(), accountId)) throw new ResourceNotFoundException("Mission event not found");
            if (req.filePath() != null && media.existsByMissionEventMissionEventIdAndFilePath(req.missionEventId(), req.filePath())) throw new IllegalArgumentException("Duplicate media reference");
            MissionEvent e = new MissionEvent(); e.setMissionEventId(req.missionEventId()); m.setMissionEvent(e);
        }
        return MediaResponse.from(media.save(m));
    }
    @Transactional public void delete(Long accountId, Long id) { Media m = media.findById(id).orElseThrow(() -> new ResourceNotFoundException("Media not found")); boolean allowed = m.getAlert() != null && alerts.findAccessible(m.getAlert().getAlertId(), accountId).isPresent(); if (m.getMissionEvent() != null) allowed |= events.existsAccessible(m.getMissionEvent().getMissionEventId(), accountId); if (!allowed) throw new ResourceNotFoundException("Media not found"); media.delete(m); }
    @Transactional public MediaResponse uploadStatus(Long accountId, Long id, MediaUploadStatusRequest req) {
        Media m=media.findById(id).orElseThrow(()->new ResourceNotFoundException("Media not found")); boolean allowed=m.getAlert()!=null&&alerts.findAccessible(m.getAlert().getAlertId(),accountId).isPresent(); if(m.getMissionEvent()!=null) allowed|=events.existsAccessible(m.getMissionEvent().getMissionEventId(),accountId); if(!allowed) throw new ResourceNotFoundException("Media not found");
        String next=req.status().toUpperCase(); if(!java.util.Set.of("PENDING","UPLOADING","AVAILABLE","FAILED","DELETED").contains(next)) throw new IllegalArgumentException("Invalid upload status"); if("AVAILABLE".equals(next)&&m.getObjectKey()==null) throw new IllegalArgumentException("AVAILABLE requires a stored object"); String current=m.getUploadStatus()==null?"PENDING":m.getUploadStatus(); if(!java.util.Set.of(current,"PENDING").contains(next)&&!("UPLOADING".equals(current)&&java.util.Set.of("AVAILABLE","FAILED").contains(next))) throw new IllegalArgumentException("Invalid upload status transition"); m.setUploadStatus(next); m.setUploadError(req.error()); m.setUploadedAt("AVAILABLE".equals(next)?LocalDateTime.now():m.getUploadedAt()); return MediaResponse.from(media.save(m));
    }
}
