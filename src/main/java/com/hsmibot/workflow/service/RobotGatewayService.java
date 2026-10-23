package com.hsmibot.workflow.service;

import com.hsmibot.common.api.ApiException;
import com.hsmibot.workflow.dto.GatewayCommandDtos;
import com.hsmibot.workflow.dto.GatewayDtos.Ack;
import com.hsmibot.workflow.dto.GatewayDtos.AckResponse;
import com.hsmibot.workflow.entity.GatewayMessage;
import com.hsmibot.workflow.entity.StepRun;
import com.hsmibot.workflow.repository.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.LocalDateTime;
import java.util.*;

@Service
public class RobotGatewayService {
    private final StepRunRepository steps; private final GatewayMessageRepository messages;
    private final GatewayCommandRepository commands; private final WorkflowStateMachine machine;
    private final WorkflowRunRepository runs; private final TaskRunRepository tasks; private final String secret;
    private final WorkflowEventService eventService; private final WorkflowGraphService graph;
    public RobotGatewayService(StepRunRepository s, GatewayMessageRepository m, GatewayCommandRepository c,
                               WorkflowStateMachine f, WorkflowRunRepository r, TaskRunRepository t, String secret) {
        this(s,m,c,f,r,t,null,secret,null);
    }
    @Autowired
    public RobotGatewayService(StepRunRepository s, GatewayMessageRepository m, GatewayCommandRepository c,
                               WorkflowStateMachine f, WorkflowRunRepository r, TaskRunRepository t,
                               WorkflowEventService eventService,
                               @Value("${app.robot.gateway.shared-secret:}") String secret,
                               WorkflowGraphService graph) {
        steps=s; messages=m; commands=c; machine=f; runs=r; tasks=t; this.secret=secret; this.eventService=eventService; this.graph=graph;
    }
    private void auth(String p){if(secret.isBlank()||p==null||!MessageDigest.isEqual(secret.getBytes(StandardCharsets.UTF_8),p.getBytes(StandardCharsets.UTF_8)))throw err(401,"GATEWAY_UNAUTHORIZED","Robot Gateway credential không hợp lệ.");}
    public void validateKey(String provided){ auth(provided); }
    @Transactional public List<GatewayCommandDtos> poll(Long robotId,int limit,String provided){auth(provided);var now=LocalDateTime.now();var out=new ArrayList<GatewayCommandDtos>();for(var c:commands.poll(robotId,now,PageRequest.of(0,Math.min(Math.max(limit,1),50)))){if(!"QUEUED".equals(c.getStatus()))continue;var step=c.getStepRun();var from=step.getStatus();c.setStatus("DELIVERED");c.setDeliveredAt(now);c.setAttempts(c.getAttempts()+1);step.setStatus("DISPATCHED");step.setDispatchedAt(now);commands.save(c);steps.save(step);record(step,"STEP_STATUS_CHANGED",from,"DISPATCHED");out.add(new GatewayCommandDtos(c.getCommandId(),step.getStepRunId(),robotId,c.getAction(),c.getPayload(),c.getCommandKey(),c.getExpiresAt(),c.getAttempts()));}return out;}
    @Transactional public AckResponse ack(Long robotId,Long stepRunId,Ack req,String provided){return ack(robotId,stepRunId,req,provided,"RESULT");}
    @Transactional public AckResponse ack(Long robotId,Long stepRunId,Ack req,String provided,String requestedType){
        auth(provided);String type=requestedType==null?"":requestedType.trim().toUpperCase();if(!Set.of("RECEIVED","RESULT").contains(type))throw err(400,"INVALID_GATEWAY_ACK_TYPE","X-Gateway-Ack-Type phải là RECEIVED hoặc RESULT.");
        StepRun step=steps.findById(stepRunId).orElseThrow(()->err(404,"STEP_RUN_NOT_FOUND","Không tìm thấy Step Run."));if(!step.getTaskRun().getWorkflowRun().getRobot().getRobotId().equals(robotId))throw err(403,"GATEWAY_ROBOT_MISMATCH","Step Run không thuộc robot này.");
        if(commands.findByStepRunStepRunId(stepRunId).filter(c->"MQTT".equals(c.getTransport())).isPresent())throw err(409,"GATEWAY_TRANSPORT_MISMATCH","Command thuộc MQTT; HTTP ACK không được phép.");
        String hash=hash(type+"|"+req.status()+"|"+Objects.toString(req.outputData(),"")+"|"+Objects.toString(req.errorMessage(),""));var prior=messages.findByMessageId(req.messageId());if(prior.isPresent()){if(!prior.get().getPayloadHash().equals(hash))throw err(409,"GATEWAY_MESSAGE_CONFLICT","messageId đã dùng cho payload khác.");return new AckResponse(req.messageId(),stepRunId,prior.get().getAckStatus(),true);}
        if("RECEIVED".equals(type))return received(robotId,step,req,hash);if("DISPATCHED".equals(req.status()))throw err(400,"INVALID_RESULT_STATUS","RESULT phải dùng RUNNING, SUCCEEDED, FAILED hoặc CANCELED.");
        var command=commands.findByStepRunStepRunId(stepRunId);var now=LocalDateTime.now();if(command.isPresent()&&command.get().getExpiresAt()!=null&&command.get().getExpiresAt().isBefore(now)&&!Set.of("SUCCEEDED","FAILED","CANCELED").contains(step.getStatus())){if(!"RECONCILING".equals(step.getStatus())){var fromLate=step.getStatus();machine.step(fromLate,"RECONCILING");step.setStatus("RECONCILING");record(step,"STEP_STATUS_CHANGED",fromLate,"RECONCILING");}step.setErrorMessage("Kết quả đến sau thời hạn; cần reconciliation.");steps.save(step);command.get().setStatus("EXPIRED");commands.save(command.get());throw err(409,"LATE_GATEWAY_RESULT","Kết quả đến sau thời hạn thực thi; không tự gửi lại lệnh.");}
        var from=step.getStatus();machine.step(from,req.status());step.setStatus(req.status());step.setOutputData(req.outputData());step.setErrorMessage(req.errorMessage());if("RUNNING".equals(req.status())&&step.getStartedAt()==null)step.setStartedAt(now);if(Set.of("SUCCEEDED","FAILED","CANCELED").contains(req.status()))step.setCompletedAt(now);steps.save(step);if(command.isPresent()){command.get().setStatus(Set.of("SUCCEEDED","FAILED","CANCELED").contains(req.status())?"ACKED":"DELIVERED");if("ACKED".equals(command.get().getStatus()))command.get().setAckedAt(now);commands.save(command.get());}saveMessage(step,req,type,hash,now);record(step,"STEP_STATUS_CHANGED",from,req.status());aggregate(step);return new AckResponse(req.messageId(),stepRunId,req.status(),false);
    }
    private AckResponse received(Long robotId,StepRun step,Ack req,String hash){if(!"DISPATCHED".equals(req.status()))throw err(400,"INVALID_DELIVERY_ACK","RECEIVED phải dùng status DISPATCHED.");if("QUEUED".equals(step.getStatus())){var from=step.getStatus();machine.step(from,"DISPATCHED");step.setStatus("DISPATCHED");step.setDispatchedAt(LocalDateTime.now());steps.save(step);record(step,"STEP_STATUS_CHANGED",from,"DISPATCHED");}else if(!"DISPATCHED".equals(step.getStatus()))throw err(409,"INVALID_DELIVERY_STATE","Không thể xác nhận nhận lệnh ở trạng thái hiện tại.");commands.findByStepRunStepRunId(step.getStepRunId()).ifPresent(c->{c.setStatus("DELIVERED");if(c.getDeliveredAt()==null)c.setDeliveredAt(LocalDateTime.now());commands.save(c);});saveMessage(step,req,"RECEIVED",hash,LocalDateTime.now());return new AckResponse(req.messageId(),step.getStepRunId(),"DISPATCHED",false);}
    private void saveMessage(StepRun step,Ack req,String type,String hash,LocalDateTime now){var msg=new GatewayMessage();msg.setMessageId(req.messageId());msg.setStepRun(step);msg.setRobot(step.getTaskRun().getWorkflowRun().getRobot());msg.setAckStatus("RECEIVED".equals(type)?"DISPATCHED":req.status());msg.setPayloadHash(hash);msg.setReceivedAt(now);messages.save(msg);}
    private void aggregate(StepRun s){if("SUCCEEDED".equals(s.getStatus())&&graph!=null)graph.activateAfter(s,null);var tr=s.getTaskRun();var all=steps.findByTaskRunTaskRunIdOrderByCreatedAtAsc(tr.getTaskRunId());var taskFrom=tr.getStatus();if(all.stream().anyMatch(x->"RUNNING".equals(x.getStatus())||"DISPATCHED".equals(x.getStatus())||"QUEUED".equals(x.getStatus())))tr.setStatus("RUNNING");else if(all.stream().allMatch(x->"SUCCEEDED".equals(x.getStatus())||"SKIPPED".equals(x.getStatus())))tr.setStatus("SUCCEEDED");else if(all.stream().anyMatch(x->"FAILED".equals(x.getStatus())))tr.setStatus("FAILED");else if(all.stream().allMatch(x->"CANCELED".equals(x.getStatus())))tr.setStatus("CANCELED");if(!Objects.equals(taskFrom,tr.getStatus())){tasks.save(tr);record(s,"TASK_STATUS_CHANGED",taskFrom,tr.getStatus());}var wr=tr.getWorkflowRun();var workflowFrom=wr.getStatus();var ts=tasks.findByWorkflowRunRunIdOrderBySequenceNoAsc(wr.getRunId());if(ts.stream().anyMatch(x->"RUNNING".equals(x.getStatus())))wr.setStatus("RUNNING");else if(ts.stream().allMatch(x->"SUCCEEDED".equals(x.getStatus())||"SKIPPED".equals(x.getStatus())))wr.setStatus("SUCCEEDED");else if(ts.stream().anyMatch(x->"FAILED".equals(x.getStatus())))wr.setStatus("FAILED");else if(ts.stream().allMatch(x->"CANCELED".equals(x.getStatus())))wr.setStatus("CANCELED");if(!Objects.equals(workflowFrom,wr.getStatus())){runs.save(wr);record(s,"RUN_STATUS_CHANGED",workflowFrom,wr.getStatus());}}
    private void record(StepRun s,String type,String from,String to){if(eventService!=null)eventService.record(s.getTaskRun().getWorkflowRun(),s.getTaskRun(),s,type,from,to);}
    private String hash(String x){try{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(x.getBytes(StandardCharsets.UTF_8)));}catch(Exception e){throw new IllegalStateException(e);}}
    private ApiException err(int s,String c,String m){return new ApiException(HttpStatus.valueOf(s),c,m);}
}
