package com.hsmibot.mission.execution;

import com.hsmibot.media.entity.Media;
import com.hsmibot.media.repository.MediaRepository;
import com.hsmibot.media.repository.MediaStorageOperationRepository;
import com.hsmibot.media.repository.MediaUploadIntentRepository;
import com.hsmibot.media.service.MediaOperationLock;
import com.hsmibot.mission.entity.MissionEvent;
import com.hsmibot.mission.repository.MissionEventRepository;
import com.hsmibot.workflow.entity.GatewayCommand;
import com.hsmibot.workflow.mqtt.MqttContract;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import java.util.Objects;
import java.util.Set;
import static com.hsmibot.house.service.HouseAccess.error;

/** Requires the coordinator to hold every Media mutex before the caller's transaction starts. */
@Component @RequiredArgsConstructor
public class MissionMediaCleanupWorker {
 private final MediaRepository media;
 private final MediaOperationLock mediaLocks;
 private final MediaUploadIntentRepository mediaIntents;
 private final MediaStorageOperationRepository mediaOperations;
 private final MissionEventRepository mediaEvents;
 private final MqttContract contract;

 @Transactional(propagation=Propagation.MANDATORY)
 public void release(GatewayCommand c){
  var ids=contract.reservedMedia(c).stream().distinct().sorted().toList();
  if(!TransactionSynchronizationManager.isSynchronizationActive() || ids.stream().anyMatch(id->!mediaLocks.heldByCurrentThread(id)))
   throw new IllegalStateException("Mission Media cleanup requires the complete mutex set before transaction");
  TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization(){
   @Override public void beforeCommit(boolean readOnly){if(ids.stream().anyMatch(id->!mediaLocks.heldByCurrentThread(id)))throw new IllegalStateException("Mission Media mutex released before cleanup commit");}
  });
  var rows=ids.stream().map(id->media.lockById(id).orElse(null)).toList();
  rows.stream().filter(Objects::nonNull).map(Media::getMissionEvent).filter(Objects::nonNull)
   .map(MissionEvent::getMissionEventId).distinct().sorted().forEach(id->mediaEvents.lockById(id).orElseThrow());
  for(var row:rows){
   if(row==null)continue;
   var event=row.getMissionEvent();var step=c.getMissionStep();
   if(event==null||event.getMission()==null||event.getMissionStep()==null||
      !Objects.equals(event.getMission().getMissionId(),step.getMissionTask().getMission().getMissionId())||
      !Objects.equals(event.getMissionStep().getMissionStepId(),step.getMissionStepId()))
    throw error(409,"MQTT_MEDIA_OWNERSHIP_MISMATCH","Media không thuộc MissionStep này.");
  }
  for(var id:ids){var intent=mediaIntents.lockByMediaId(id).orElse(null);if(intent!=null&&!"FINALIZED".equals(intent.getStatus()))throw error(409,"MQTT_MEDIA_OPERATION_PENDING","Media đang được xử lý.");}
  for(var id:ids)for(var op:mediaOperations.lockByMediaId(id))if(!Set.of("FINALIZED","ABORTED").contains(op.getStatus()))throw error(409,"MQTT_MEDIA_OPERATION_PENDING","Media đang được xử lý.");
  for(var row:rows)if(row!=null&&Set.of("PENDING","UPLOADING","FAILED").contains(Objects.requireNonNullElse(row.getUploadStatus(),"PENDING"))){row.setUploadStatus("FAILED");row.setUploadError("Step did not run");}
 }
}
