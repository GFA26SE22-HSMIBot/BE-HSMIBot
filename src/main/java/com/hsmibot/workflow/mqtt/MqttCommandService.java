package com.hsmibot.workflow.mqtt;

import com.hsmibot.common.api.ApiException;
import com.hsmibot.mission.execution.MissionExecutionService;
import com.hsmibot.workflow.entity.*;
import com.hsmibot.workflow.repository.*;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import lombok.RequiredArgsConstructor;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.*;
import java.util.*;

@Service @RequiredArgsConstructor
public class MqttCommandService {
 public record Publication(String payload,long expirySeconds){}
 private final GatewayCommandRepository commands;
 private final GatewayMessageRepository messages;
 private final com.hsmibot.media.repository.MediaRepository media;
 private final MissionExecutionService execution;
 private final MqttSettings settings;
 private final MqttContract contract;
 private final MqttMediaCoordinator mediaCoordinator;
 private final Clock clock;
 private LocalDateTime now(){return LocalDateTime.ofInstant(clock.instant(),ZoneOffset.UTC);}
 /** Missions that still have commands to send, to acknowledge or to expire. */
 @Transactional(readOnly=true) public List<Long> pending(){return commands.mqttPendingMissions(PageRequest.of(0,50));}
 public Publication prepare(Long missionId){return prepare(missionId,true);}
 /**
  * One WORKFLOW message carrying every command of the Mission the Robot has not acknowledged yet (normally all
  * its Robot steps, sent once at start). It is resent after retrySeconds only until the COMMAND_ACK arrives.
  */
 public Publication prepare(Long missionId,boolean connected){return mediaCoordinator.forMission(missionId,()->prepareLocked(missionId,connected));}
 private Publication prepareLocked(Long missionId,boolean connected){
  var m=execution.lock(missionId);var send=new ArrayList<GatewayCommand>();
  // Emergency pause preserves the outstanding workflow until it is resumed.
  if("PAUSED".equals(m.getStatus()))return null;
  for(var c:commands.forMission(missionId)){
   if(!"MQTT".equals(c.getTransport())||!Objects.equals(c.getRobot().getRobotId(),settings.getRobotDatabaseId())||!Set.of("QUEUED","DELIVERED","RECEIVED").contains(c.getStatus()))continue;
   // MOVE_TO_POINT: expiresAt is the ACK wait. Once the Robot has accepted the message, a long Nav2
   // run must not expire the step. A later step waiting on that move keeps its own window too.
   boolean past=!now().isBefore(c.getExpiresAt());
   boolean moveAccepted=past&&"MOVE_TO_POINT".equals(c.getAction())&&"RECEIVED".equals(c.getStatus());
   boolean behindMove=past&&execution.blockedByOpenMove(missionId,c.getCommandId());
   if(past&&!moveAccepted&&!behindMove){mediaCoordinator.requireNoUnresolvedOperations(missionId);execution.expire(c);continue;}
   if("RECEIVED".equals(c.getStatus()))continue;
   if(!connected||!"RUNNING".equals(m.getStatus()))continue;
   if(c.getDeliveredAt()!=null&&now().isBefore(c.getDeliveredAt().plusSeconds(settings.getRetrySeconds())))continue;
   var s=c.getMissionStep();if(!Set.of("QUEUED","DISPATCHED").contains(s.getStatus()))continue;
   s.setStatus("DISPATCHED");if(s.getStartedAt()==null)s.setStartedAt(now());
   var t=s.getMissionTask();t.setStatus("RUNNING");if(t.getStartedAt()==null)t.setStartedAt(now());
   c.setStatus("DELIVERED");c.setDeliveredAt(now());c.setAttempts(c.getAttempts()+1);send.add(c);
  }
  // Expiry 1 s: the broker never hands a stale copy to a Robot that reconnects later.
  return send.isEmpty()?null:new Publication(contract.workflow(m,send),1);
 }
 public String receive(JsonNode n){return mediaCoordinator.forCommand(n.path("commandId").asLong(),()->receiveLocked(n));}
 private String receiveLocked(JsonNode n){
  var c=locked(n.path("commandId").asLong());var s=c.getMissionStep();var m=s.getMissionTask().getMission();
  if(!"MQTT".equals(c.getTransport())||!Objects.equals(settings.getRobotDatabaseId(),c.getRobot().getRobotId())
    ||!c.getRobot().getRobotId().equals(m.getRobot().getRobotId())||n.path("missionId").asLong()!=m.getMissionId()||n.path("missionStepId").asLong()!=s.getMissionStepId())throw err(403,"MQTT_COMMAND_MISMATCH");
  boolean result="STEP_RESULT".equals(n.path("type").asText());
  String successAction=result&&"SUCCEEDED".equals(n.path("status").asText())?MqttContract.successAction(n.path("output")):null;
  boolean emergencyPausedPreview=MqttContract.EMERGENCY_PAUSED.equals(successAction);
  boolean missionResumedPreview=MqttContract.MISSION_RESUMED.equals(successAction)&&"PATROL_ZONE".equals(c.getAction());
  boolean emergencyResult=emergencyPausedPreview||missionResumedPreview;
  if(result&&"SUCCEEDED".equals(n.path("status").asText())&&!emergencyResult
    &&!(MqttContract.isWait(c)?"WAIT":c.getAction()).equals(successAction))throw MqttContract.invalid();
  if(result&&"SUCCEEDED".equals(n.path("status").asText())&&!emergencyResult&&MqttContract.isWait(c)&&n.path("output").path("duration_seconds").asInt()!=contract.waitSeconds(c))throw MqttContract.invalid();
  // Pause/resume are intermediate reports, not the command's final result. Each session
  // needs independent deduplication so a later resume or terminal result is not a conflict.
  String key=emergencyResult?"mqtt:"+successAction+":"+c.getCommandId()+":"+n.path("output").path("sessionId").asText()
    :"mqtt:"+(result?"result:":"received:")+c.getCommandId();String hash=hash(n);
  var old=messages.findByMessageId(key);
  if(old.isPresent()){if(!hash.equals(old.get().getPayloadHash()))throw err(409,"MQTT_RESULT_CONFLICT");return result?contract.resultAck(c):null;}
  if(result||(!result&&!now().isBefore(c.getExpiresAt())))mediaCoordinator.requireNoUnresolvedOperations(m.getMissionId());
  if(result&&"SUCCEEDED".equals(n.path("status").asText())&&!emergencyResult&&"CAPTURE_MEDIA".equals(c.getAction()))validateCapture(c,n.path("output"));
  if(result&&"SUCCEEDED".equals(n.path("status").asText())&&!emergencyResult&&"ANALYZE_VISION".equals(c.getAction()))validateEvidence(c,n.path("output"));
  if(result&&"SUCCEEDED".equals(n.path("status").asText())&&"PATROL_ZONE".equals(c.getAction())
    &&!emergencyPausedPreview&&!missionResumedPreview)
    validatePatrol(c,n.path("output"));
  if("ACKED".equals(c.getStatus())&&!result)return null;
  if(result&&Set.of("COMPLETED","FAILED","CANCELLED").contains(m.getStatus())&&Set.of("DELIVERED","RECEIVED","EXPIRED").contains(c.getStatus())){
   // The Mission already ended (e.g. an earlier step failed): acknowledge the Robot's report of a queued step, change nothing.
   c.setStatus("ACKED");c.setAckedAt(now());receipt(key,c,s,hash,s.getStatus());
   if(!"SUCCEEDED".equals(n.path("status").asText()))execution.releaseReservedMedia(c);
   else if("PATROL_ZONE".equals(c.getAction()))releaseUnusedEvidence(c,n);
   return contract.resultAck(c);
  }
  boolean emergencyPaused=emergencyPausedPreview;
  boolean missionResumed=missionResumedPreview;
  // Emergency pause may arrive while mission is still RUNNING (pausing) — not only PAUSED.
  // Resume STEP_RESULT arrives while mission is PAUSED.
  if(!Set.of("DELIVERED","RECEIVED","EXPIRED").contains(c.getStatus())||!Set.of("DISPATCHED","RUNNING","RECONCILING").contains(s.getStatus())
    ||!(Set.of("RUNNING","CANCEL_REQUESTED","RECONCILING").contains(m.getStatus())
      ||(emergencyPaused&&Set.of("RUNNING","PAUSED").contains(m.getStatus()))
      ||(missionResumed&&Set.of("PAUSED","RUNNING").contains(m.getStatus()))))
   throw err(409,"MQTT_STATE_INVALID");
  // Matching genuine terminal evidence can resolve uncertainty after deadline; never redispatch it.
  if(!result&&!now().isBefore(c.getExpiresAt())){execution.expire(c);return null;}
  if(!result&&"DELIVERED".equals(c.getStatus()))c.setStatus("RECEIVED"); // stop resending the WORKFLOW message
  if(result){
   if(emergencyPaused){
    // Persist pause/checkpoint; keep gateway_command RECEIVED so WORKFLOW is not resent while PAUSED.
    // Do not mark ACKED/complete — that would finish the patrol step and lose resume semantics.
    if(!"RECEIVED".equals(c.getStatus()))c.setStatus("RECEIVED");
    execution.confirmEmergencyPause(c,n.path("output"));
    receipt(key,c,s,hash,"RUNNING");
    return contract.resultAck(c);
   }
   if(missionResumed){
    if(!"RECEIVED".equals(c.getStatus()))c.setStatus("RECEIVED");
    execution.confirmEmergencyResume(c,n.path("output"));
    receipt(key,c,s,hash,"RUNNING");
    return contract.resultAck(c);
   }
   c.setStatus("ACKED");c.setAckedAt(now()); // before completing: ending the Mission must not CANCEL this step
   if("CAPTURE_MEDIA".equals(c.getAction())){
    var captured=media.lockById(contract.captureMediaId(c)).orElseThrow(MqttContract::invalid);
    if("SUCCEEDED".equals(n.path("status").asText())&&"VIDEO".equals(captured.getMediaType()))captured.setDuration((int)Math.round(n.path("output").path("duration_seconds").asDouble()));
    else if(!"SUCCEEDED".equals(n.path("status").asText())&&mayFailCapture(captured.getUploadStatus())){captured.setUploadStatus("FAILED");captured.setUploadError("Capture did not complete");}
   }
   boolean evidence=contract.evidenceRequested(c);
   if(evidence||"PATROL_ZONE".equals(c.getAction()))releaseUnusedEvidence(c,n);
   String output=n.path("output").isNull()?null:n.path("output").toString();
   // Uploaded evidence still needs Backend face analysis before the step (and any CHECK_IF on it) may complete.
   if(evidence&&"SUCCEEDED".equals(n.path("status").asText())&&!n.path("output").path("evidence").isNull())execution.awaitAnalysis(s,output);
   else execution.complete(s,n.path("status").asText(),output,n.path("error").isNull()?null:n.path("error").asText());
  }
  receipt(key,c,s,hash,result?s.getStatus():"DISPATCHED");
  return result?contract.resultAck(c):null;
 }
 private void receipt(String key,GatewayCommand c,com.hsmibot.mission.entity.MissionStep s,String hash,String ackStatus){
  var receipt=new GatewayMessage();receipt.setMessageId(key);receipt.setRobot(c.getRobot());receipt.setMissionStep(s);receipt.setPayloadHash(hash);receipt.setAckStatus(ackStatus);receipt.setReceivedAt(now());messages.save(receipt);
 }
 private GatewayCommand locked(Long id){execution.lock(commands.missionId(id).orElseThrow(MqttContract::invalid));return commands.lockById(id).orElseThrow(MqttContract::invalid);}
 private void validateCapture(GatewayCommand command,JsonNode output){
  var input=contract.captureInput(command);
  if(output.path("media_id").asLong()!=input.path("media_id").asLong()||!output.path("mode").equals(input.path("mode")))throw MqttContract.invalid();
  var captured=media.lockById(contract.captureMediaId(command)).orElseThrow(MqttContract::invalid);
  requireStored(command,captured,output.path("mime_type").asText(),output.path("size_bytes").asLong());
 }
 /** Evidence only for a command that asked for it, and only media reserved for this step that the Backend already stored. */
 private void validateEvidence(GatewayCommand command,JsonNode output){
  boolean requested=contract.evidenceRequested(command);
  if(output.has("evidence")!=requested)throw MqttContract.invalid();
  if(!requested||output.path("evidence").isNull())return;
  var detect=contract.captureInput(command).path("on_detect");var reserved=new HashSet<Long>();
  detect.path("media_ids").forEach(id->reserved.add(id.asLong()));
  if(output.path("evidence").path("media").size()>detect.path("max_images").asInt())throw MqttContract.invalid();
  for(var item:output.path("evidence").path("media")){
   if(!reserved.contains(item.path("media_id").asLong()))throw MqttContract.invalid();
   var stored=media.lockById(item.path("media_id").asLong()).orElseThrow(MqttContract::invalid);
   requireStored(command,stored,"image/jpeg",item.path("size_bytes").asLong());
  }
 }
 /** One stop per waypoint; an image only for its own waypoint's reserved Media, already stored for this step. */
 private void validatePatrol(GatewayCommand command,JsonNode output){
  var waypoints=contract.captureInput(command).path("waypoints");var stops=output.path("stops");
  if(stops.size()!=waypoints.size())throw MqttContract.invalid();
  for(int i=0;i<stops.size();i++){
   var id=stops.get(i).path("media_id");if(id.isNull())continue;
   if(id.asLong()!=waypoints.get(i).path("media_id").asLong())throw MqttContract.invalid();
   requireStepMedia(command,media.lockById(id.asLong()).orElseThrow(MqttContract::invalid),"image/jpeg");
  }
 }
 /** Reserved evidence the Robot did not report (fewer good frames, nobody seen, failure) can never become AVAILABLE later. */
 private void releaseUnusedEvidence(GatewayCommand command,JsonNode n){
  var used=new HashSet<Long>();
  if("SUCCEEDED".equals(n.path("status").asText())){
   n.path("output").path("evidence").path("media").forEach(m->used.add(m.path("media_id").asLong()));
   n.path("output").path("stops").forEach(stop->{if(stop.path("media_id").isIntegralNumber())used.add(stop.path("media_id").asLong());});
  }
  for(var id:contract.reservedMedia(command)){
   if(used.contains(id))continue;
   media.lockById(id).filter(m->mayFailCapture(m.getUploadStatus())).ifPresent(m->{m.setUploadStatus("FAILED");m.setUploadError("Evidence not captured");});
  }
 }
 private static boolean mayFailCapture(String status){return Set.of("PENDING","UPLOADING","FAILED").contains(Objects.requireNonNullElse(status,"PENDING"));}
 private void requireStored(GatewayCommand command,com.hsmibot.media.entity.Media captured,String mimeType,long size){
  requireStepMedia(command,captured,mimeType);
  if(!Objects.equals(captured.getFileSize(),size))throw MqttContract.invalid();
 }
 private void requireStepMedia(GatewayCommand command,com.hsmibot.media.entity.Media captured,String mimeType){
  if(!"AVAILABLE".equals(captured.getUploadStatus())||captured.getObjectKey()==null
    ||!Objects.equals(captured.getMimeType(),mimeType)
    ||captured.getMissionEvent()==null||captured.getMissionEvent().getMissionStep()==null
    ||!Objects.equals(captured.getMissionEvent().getMissionStep().getMissionStepId(),command.getMissionStep().getMissionStepId())
    ||captured.getMissionEvent().getMission()==null||captured.getMissionEvent().getMission().getMissionId()==null
    ||command.getMissionStep().getMissionTask()==null
    ||command.getMissionStep().getMissionTask().getMission()==null
    ||!Objects.equals(captured.getMissionEvent().getMission().getMissionId(),command.getMissionStep().getMissionTask().getMission().getMissionId()))throw MqttContract.invalid();
 }
 private ApiException err(int status,String code){return new ApiException(HttpStatus.valueOf(status),code,"MQTT command/result không khớp trạng thái hoặc định danh Mission.");}
 private String hash(JsonNode n){var sorted=new TreeMap<String,JsonNode>();n.properties().forEach(e->sorted.put(e.getKey(),e.getValue()));try{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(sorted.toString().getBytes(StandardCharsets.UTF_8)));}catch(Exception e){throw new IllegalStateException(e);}}
}
