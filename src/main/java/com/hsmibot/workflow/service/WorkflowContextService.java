package com.hsmibot.workflow.service;

import com.hsmibot.workflow.entity.*; import com.hsmibot.workflow.repository.*;
import org.springframework.stereotype.Service; import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.*; import tools.jackson.databind.json.JsonMapper; import tools.jackson.databind.node.ObjectNode; import java.time.LocalDateTime; import java.util.*;

@Service
public class WorkflowContextService {
 private final WorkflowRunContextRepository contexts; private final JsonMapper json;
 public WorkflowContextService(WorkflowRunContextRepository c,JsonMapper j){contexts=c;json=j;}
 @Transactional public void initialize(WorkflowRun run){if(contexts.findByWorkflowRunRunId(run.getRunId()).isPresent())return;var c=new WorkflowRunContext();c.setWorkflowRun(run);c.setContextJson("{}");c.setVersion(0);c.setUpdatedAt(LocalDateTime.now());contexts.save(c);}
 @Transactional public void record(StepRun step){var c=contexts.findByWorkflowRunRunId(step.getTaskRun().getWorkflowRun().getRunId()).orElseGet(()->{var n=new WorkflowRunContext();n.setWorkflowRun(step.getTaskRun().getWorkflowRun());n.setContextJson("{}");return n;});ObjectNode root=object(c.getContextJson());ObjectNode steps=root.withObject("steps");ObjectNode value=steps.withObject(String.valueOf(step.getStepRunId()));value.put("status",step.getStatus());try{value.set("output",step.getOutputData()==null?json.createObjectNode():json.readTree(step.getOutputData()));}catch(Exception e){value.put("output_raw",step.getOutputData());}c.setContextJson(root.toString());c.setCurrentStepId(step.getStepRunId());c.setVersion(c.getVersion()+1);c.setUpdatedAt(LocalDateTime.now());contexts.save(c);}
 public JsonNode resolve(WorkflowRun run,String operand){if(operand==null)return json.createObjectNode();if(!operand.startsWith("steps."))return json.createObjectNode().put("_value",operand).get("_value");JsonNode n=object(contexts.findByWorkflowRunRunId(run.getRunId()).map(WorkflowRunContext::getContextJson).orElse("{}")).path("steps");for(String part:operand.substring("steps.".length()).split("\\.")){n=n.path(part);}return n;}
 public boolean compare(WorkflowRun run,JsonNode p){JsonNode left=resolve(run,p.path("left_operand").asText());JsonNode right=p.get("right_operand");String op=p.path("operator").asText().toUpperCase(Locale.ROOT);if("IN".equals(op)||"NOT_IN".equals(op)){boolean found=right!=null&&right.isArray()&&java.util.stream.StreamSupport.stream(right.spliterator(),false).anyMatch(v->same(left,v));return "IN".equals(op)?found:!found;}int cmp=compareValues(left,right);return switch(op){case "EQ"->cmp==0;case "NE"->cmp!=0;case "GT"->cmp>0;case "GTE"->cmp>=0;case "LT"->cmp<0;case "LTE"->cmp<=0;default->false;};}
 private int compareValues(JsonNode a,JsonNode b){if(a==null||a.isMissingNode()||b==null)return a==b?0:-1;if(a.isNumber()&&b.isNumber())return Double.compare(a.asDouble(),b.asDouble());return a.asText().compareTo(b.asText());}
 private boolean same(JsonNode a,JsonNode b){return compareValues(a,b)==0;}
 private ObjectNode object(String raw){try{JsonNode n=raw==null?null:json.readTree(raw);return n!=null&&n.isObject()?(ObjectNode)n:json.createObjectNode();}catch(Exception e){return json.createObjectNode();}}
}
