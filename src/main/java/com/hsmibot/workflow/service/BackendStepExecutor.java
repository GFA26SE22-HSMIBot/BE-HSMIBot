package com.hsmibot.workflow.service;

import com.hsmibot.workflow.domain.*; import com.hsmibot.workflow.entity.StepRun; import com.hsmibot.workflow.repository.StepRunRepository;
import org.springframework.scheduling.annotation.Scheduled; import org.springframework.stereotype.Service; import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper; import java.time.LocalDateTime; import java.util.*;

@Service
public class BackendStepExecutor {
 private final com.hsmibot.workflow.repository.GatewayCommandRepository commands;
 private final StepRunRepository steps; private final CapabilityRegistry registry; private final WorkflowContextService context; private final WorkflowEventService events; private final JsonMapper json; private final WorkflowGraphService graph;
 public BackendStepExecutor(StepRunRepository s,CapabilityRegistry r,WorkflowContextService c,WorkflowEventService e,JsonMapper j,WorkflowGraphService g,com.hsmibot.workflow.repository.GatewayCommandRepository commands){this.commands=commands;steps=s;registry=r;context=c;events=e;json=j;graph=g;}
 @Scheduled(fixedDelayString="${app.workflow.backend-executor-delay:1000}") @Transactional public void runDue(){for(var s:steps.findByStatusAndActionIn("QUEUED",Set.of("CHECK_IF","WAIT"))) execute(s);for(var s:steps.findByStatusAndActionIn("RUNNING",Set.of("WAIT"))) execute(s);}
 @Transactional public void execute(StepRun s){if(commands.findByStepRunStepRunId(s.getStepRunId()).filter(c->"MQTT".equals(c.getTransport())).isPresent()||!registry.isBackendOwned(s.getAction()))return;var now=LocalDateTime.now();var p=parse(s.getInputData());if("WAIT".equalsIgnoreCase(s.getAction())){if(s.getResumeAt()==null){s.setStatus("RUNNING");s.setStartedAt(now);s.setResumeAt(now.plusSeconds(p.path("duration_seconds").asLong()));steps.save(s);return;}if(now.isBefore(s.getResumeAt()))return;complete(s,"{\"action\":\"WAIT\",\"status\":\"ELAPSED\"}");return;}if("CHECK_IF".equalsIgnoreCase(s.getAction())){boolean met=context.compare(s.getTaskRun().getWorkflowRun(),p);complete(s,"{\"action\":\"CHECK_IF\",\"condition_met\":"+met+",\"next_step_id\":"+quote(met?p.path("on_true").asText():p.path("on_false").asText())+"}");}}
 private void complete(StepRun s,String output){var from=s.getStatus();s.setStatus("SUCCEEDED");s.setOutputData(output);s.setStartedAt(s.getStartedAt()==null?LocalDateTime.now():s.getStartedAt());s.setCompletedAt(LocalDateTime.now());steps.save(s);context.record(s);events.record(s.getTaskRun().getWorkflowRun(),s.getTaskRun(),s,"STEP_STATUS_CHANGED",from,"SUCCEEDED");String target=null;if("CHECK_IF".equalsIgnoreCase(s.getAction())){var p=parse(s.getInputData());boolean met=context.compare(s.getTaskRun().getWorkflowRun(),p);target=p.path(met?"on_true":"on_false").asText();}graph.activateAfter(s,target);}
 private tools.jackson.databind.JsonNode parse(String raw){try{return raw==null?json.createObjectNode():json.readTree(raw);}catch(Exception e){throw new IllegalArgumentException("Step params không hợp lệ.");}}
 private String quote(String v){return "\""+v.replace("\\","\\\\").replace("\"","\\\"")+"\"";}
}
