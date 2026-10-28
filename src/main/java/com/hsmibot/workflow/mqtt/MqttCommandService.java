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
 private final MissionExecutionService execution;
 private final MqttSettings settings;
 private final MqttContract contract;
 private final Clock clock;
 private LocalDateTime now(){return LocalDateTime.ofInstant(clock.instant(),ZoneOffset.UTC);}
 @Transactional(readOnly=true) public List<Long> pending(){return commands.mqttPending(PageRequest.of(0,50));}
 @Transactional public Publication prepare(Long id){return prepare(id,true);}
 @Transactional public Publication prepare(Long id,boolean connected){
  var c=locked(id);var s=c.getMissionStep();var m=s.getMissionTask().getMission();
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
 @Transactional public String receive(JsonNode n){
  var c=locked(n.path("commandId").asLong());var s=c.getMissionStep();var m=s.getMissionTask().getMission();
  if(!"MQTT".equals(c.getTransport())||!Objects.equals(settings.getRobotDatabaseId(),c.getRobot().getRobotId())
    ||!c.getRobot().getRobotId().equals(m.getRobot().getRobotId())||n.path("missionId").asLong()!=m.getMissionId()||n.path("missionStepId").asLong()!=s.getMissionStepId())throw err(403,"MQTT_COMMAND_MISMATCH");
  boolean result="STEP_RESULT".equals(n.path("type").asText());String key="mqtt:"+(result?"result:":"received:")+c.getCommandId();String hash=hash(n);
  var old=messages.findByMessageId(key);
  if(old.isPresent()){if(!hash.equals(old.get().getPayloadHash()))throw err(409,"MQTT_RESULT_CONFLICT");return result?contract.resultAck(c):null;}
  if("ACKED".equals(c.getStatus())&&!result)return null;
  if(!Set.of("DELIVERED","EXPIRED").contains(c.getStatus())||!Set.of("DISPATCHED","RUNNING","RECONCILING").contains(s.getStatus())||!Set.of("RUNNING","CANCEL_REQUESTED","RECONCILING").contains(m.getStatus()))throw err(409,"MQTT_STATE_INVALID");
  // Matching genuine terminal evidence can resolve uncertainty after deadline; never redispatch it.
  if(!result&&!now().isBefore(c.getExpiresAt())){execution.expire(c);return null;}
  if(result){execution.complete(s,n.path("status").asText(),n.path("output").isNull()?null:n.path("output").toString(),n.path("error").isNull()?null:n.path("error").asText());c.setStatus("ACKED");c.setAckedAt(now());}
  var receipt=new GatewayMessage();receipt.setMessageId(key);receipt.setRobot(c.getRobot());receipt.setMissionStep(s);receipt.setPayloadHash(hash);receipt.setAckStatus(result?s.getStatus():"DISPATCHED");receipt.setReceivedAt(now());messages.save(receipt);
  return result?contract.resultAck(c):null;
 }
 private GatewayCommand locked(Long id){execution.lock(commands.missionId(id).orElseThrow(MqttContract::invalid));return commands.lockById(id).orElseThrow(MqttContract::invalid);}
 private ApiException err(int status,String code){return new ApiException(HttpStatus.valueOf(status),code,"MQTT command/result không khớp trạng thái hoặc định danh Mission.");}
 private String hash(JsonNode n){var sorted=new TreeMap<String,JsonNode>();n.properties().forEach(e->sorted.put(e.getKey(),e.getValue()));try{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(sorted.toString().getBytes(StandardCharsets.UTF_8)));}catch(Exception e){throw new IllegalStateException(e);}}
}
