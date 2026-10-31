package com.hsmibot.workflow.mqtt;

import com.hsmibot.common.api.ApiException;
import com.hsmibot.house.service.HouseAccess;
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
 private final HouseAccess access;
 private final Clock clock;
 private LocalDateTime now(){return LocalDateTime.ofInstant(clock.instant(),ZoneOffset.UTC);}
 @Transactional(readOnly=true) public List<Long> pending(){return commands.mqttPending(PageRequest.of(0,50));}
 @Transactional public Publication prepare(Long id){return prepare(id,true);}
 @Transactional public Publication prepare(Long id,boolean connected){
  var c=locked(id);var s=c.getMissionStep();var m=s.getMissionTask().getMission();
  if(MqttContract.isNavigation(c)){
   // Only the owned 50 ms lease may publish navigation; a never-armed command (e.g. restart before arming) just expires.
   if("QUEUED".equals(c.getStatus())&&c.getAttempts()==0&&"RUNNING".equals(m.getStatus())&&!now().isBefore(c.getExpiresAt()))execution.expire(c);
   return null;
  }
  if(!"MQTT".equals(c.getTransport())||!Objects.equals(c.getRobot().getRobotId(),settings.getRobotDatabaseId())||!Set.of("QUEUED","DELIVERED").contains(c.getStatus()))return null;
  if(!now().isBefore(c.getExpiresAt())){execution.expire(c);return null;}
  if(!connected||!"RUNNING".equals(m.getStatus()))return null;
  if(c.getDeliveredAt()!=null&&now().isBefore(c.getDeliveredAt().plusSeconds(settings.getRetrySeconds())))return null;
  if(!Set.of("QUEUED","DISPATCHED").contains(s.getStatus()))return null;
  s.setStatus("DISPATCHED");if(s.getStartedAt()==null)s.setStartedAt(now());
  var t=s.getMissionTask();t.setStatus("RUNNING");if(t.getStartedAt()==null)t.setStartedAt(now());
  c.setStatus("DELIVERED");c.setDeliveredAt(now());c.setAttempts(c.getAttempts()+1);
  return new Publication(contract.command(c),Math.max(1,Duration.between(now(),c.getExpiresAt()).toSeconds()));
 }
 /** Each renewal republishes the identical frozen COMMAND with MQTT 5 expiry 1 s; none is a new goal. */
 @Transactional public Publication prepareNavigation(Long id){
  var c=locked(id);var s=c.getMissionStep();var m=s.getMissionTask().getMission();
  if(!MqttContract.isNavigation(c)||!"MQTT".equals(c.getTransport())||!Objects.equals(c.getRobot().getRobotId(),settings.getRobotDatabaseId()))throw MqttContract.invalid();
  if(!Set.of("QUEUED","DELIVERED").contains(c.getStatus())||!"RUNNING".equals(m.getStatus())||!Set.of("QUEUED","DISPATCHED").contains(s.getStatus()))return null;
  if(!settings.navigationAuthorized())throw MqttContract.invalid();
  if(m.getRequestedBy()!=null)access.member(m.getRequestedBy().getAccountId(),m.getRobot().getHouse().getHouseId());
  int timeout=contract.navigationInput(c).path("timeout_seconds").asInt();
  if(!now().isBefore(c.getExpiresAt())||(s.getStartedAt()!=null&&!now().isBefore(s.getStartedAt().plusSeconds(timeout)))){fence(c);return null;}
  if(c.getAttempts()==0){
   if(!now().plusSeconds(timeout+2L).isBefore(c.getExpiresAt()))throw MqttContract.invalid();
   c.setPayload(contract.command(c)); // freeze the complete committed body, including identity/expiry
   s.setStatus("DISPATCHED");s.setStartedAt(now());
   var t=s.getMissionTask();t.setStatus("RUNNING");if(t.getStartedAt()==null)t.setStartedAt(now());
  }
  c.setStatus("DELIVERED");c.setDeliveredAt(now());c.setAttempts(c.getAttempts()+1);
  return new Publication(c.getPayload(),1);
 }
 @Transactional public void fenceNavigation(Long id){var c=locked(id);if(MqttContract.isNavigation(c))fence(c);}
 private void fence(GatewayCommand c){
  var s=c.getMissionStep();var m=s.getMissionTask().getMission();
  if(!Set.of("QUEUED","DELIVERED").contains(c.getStatus())||!"RUNNING".equals(m.getStatus()))return;
  if(c.getAttempts()==0){execution.expire(c);return;}
  s.setStatus("RECONCILING");s.setErrorMessage("Navigation lease đã dừng; chờ kết quả Robot, không tự chạy lại.");
  m.setStatus("RECONCILING");m.setErrorMessage(s.getErrorMessage());
 }
 @Transactional public String receive(JsonNode n){
  var c=locked(n.path("commandId").asLong());var s=c.getMissionStep();var m=s.getMissionTask().getMission();
  if(!"MQTT".equals(c.getTransport())||!Objects.equals(settings.getRobotDatabaseId(),c.getRobot().getRobotId())
    ||!c.getRobot().getRobotId().equals(m.getRobot().getRobotId())||n.path("missionId").asLong()!=m.getMissionId()||n.path("missionStepId").asLong()!=s.getMissionStepId())throw err(403,"MQTT_COMMAND_MISMATCH");
  boolean result="STEP_RESULT".equals(n.path("type").asText());
  if(result&&"SUCCEEDED".equals(n.path("status").asText())&&!(MqttContract.isWait(c)?"WAIT":c.getAction()).equals(MqttContract.successAction(n.path("output"))))throw MqttContract.invalid();
  String key="mqtt:"+(result?"result:":"received:")+c.getCommandId();String hash=hash(n);
  var old=messages.findByMessageId(key);
  if(old.isPresent()){if(!hash.equals(old.get().getPayloadHash()))throw err(409,"MQTT_RESULT_CONFLICT");return result?contract.resultAck(c):null;}
  if(result&&"SUCCEEDED".equals(n.path("status").asText())&&"CAPTURE_MEDIA".equals(c.getAction()))validateCapture(c,n.path("output"));
  if(result&&"SUCCEEDED".equals(n.path("status").asText())&&"ANALYZE_VISION".equals(c.getAction()))validateEvidence(c,n.path("output"));
  if("ACKED".equals(c.getStatus())&&!result)return null;
  if(!Set.of("DELIVERED","EXPIRED").contains(c.getStatus())||!Set.of("DISPATCHED","RUNNING","RECONCILING").contains(s.getStatus())||!Set.of("RUNNING","CANCEL_REQUESTED","RECONCILING").contains(m.getStatus()))throw err(409,"MQTT_STATE_INVALID");
  // Matching genuine terminal evidence can resolve uncertainty after deadline; never redispatch it.
  if(!result&&!now().isBefore(c.getExpiresAt())){execution.expire(c);return null;}
  if(result){
   if("CAPTURE_MEDIA".equals(c.getAction())){
    var captured=media.lockById(contract.captureMediaId(c)).orElseThrow(MqttContract::invalid);
    if("SUCCEEDED".equals(n.path("status").asText())&&"VIDEO".equals(captured.getMediaType()))captured.setDuration((int)Math.round(n.path("output").path("duration_seconds").asDouble()));
    else if(!"SUCCEEDED".equals(n.path("status").asText())&&!"AVAILABLE".equals(captured.getUploadStatus())){captured.setUploadStatus("FAILED");captured.setUploadError("Capture did not complete");}
   }
   boolean evidence=contract.evidenceRequested(c);
   if(evidence)releaseUnusedEvidence(c,n);
   String output=n.path("output").isNull()?null:n.path("output").toString();
   // Uploaded evidence still needs Backend face analysis before the step (and any CHECK_IF on it) may complete.
   if(evidence&&"SUCCEEDED".equals(n.path("status").asText())&&!n.path("output").path("evidence").isNull())execution.awaitAnalysis(s,output);
   else execution.complete(s,n.path("status").asText(),output,n.path("error").isNull()?null:n.path("error").asText());
   c.setStatus("ACKED");c.setAckedAt(now());
  }
  var receipt=new GatewayMessage();receipt.setMessageId(key);receipt.setRobot(c.getRobot());receipt.setMissionStep(s);receipt.setPayloadHash(hash);receipt.setAckStatus(result?s.getStatus():"DISPATCHED");receipt.setReceivedAt(now());messages.save(receipt);
  return result?contract.resultAck(c):null;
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
 /** Reserved evidence the Robot did not report (fewer good frames, failure) can never become AVAILABLE later. */
 private void releaseUnusedEvidence(GatewayCommand command,JsonNode n){
  var used=new HashSet<Long>();
  if("SUCCEEDED".equals(n.path("status").asText()))n.path("output").path("evidence").path("media").forEach(m->used.add(m.path("media_id").asLong()));
  for(var id:contract.captureInput(command).path("on_detect").path("media_ids")){
   if(used.contains(id.asLong()))continue;
   media.lockById(id.asLong()).filter(m->!"AVAILABLE".equals(m.getUploadStatus())).ifPresent(m->{m.setUploadStatus("FAILED");m.setUploadError("Evidence not captured");});
  }
 }
 private void requireStored(GatewayCommand command,com.hsmibot.media.entity.Media captured,String mimeType,long size){
  if(!"AVAILABLE".equals(captured.getUploadStatus())||captured.getObjectKey()==null
    ||!Objects.equals(captured.getMimeType(),mimeType)
    ||!Objects.equals(captured.getFileSize(),size)
    ||captured.getMissionEvent()==null||captured.getMissionEvent().getMissionStep()==null
    ||!Objects.equals(captured.getMissionEvent().getMissionStep().getMissionStepId(),command.getMissionStep().getMissionStepId()))throw MqttContract.invalid();
 }
 private ApiException err(int status,String code){return new ApiException(HttpStatus.valueOf(status),code,"MQTT command/result không khớp trạng thái hoặc định danh Mission.");}
 private String hash(JsonNode n){var sorted=new TreeMap<String,JsonNode>();n.properties().forEach(e->sorted.put(e.getKey(),e.getValue()));try{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(sorted.toString().getBytes(StandardCharsets.UTF_8)));}catch(Exception e){throw new IllegalStateException(e);}}
}
