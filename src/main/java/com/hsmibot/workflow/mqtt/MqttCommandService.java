package com.hsmibot.workflow.mqtt;

import com.hsmibot.common.api.ApiException;
import com.hsmibot.workflow.entity.*;
import com.hsmibot.workflow.repository.*;
import com.hsmibot.workflow.service.*;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.LocalDateTime;
import java.util.*;

@Service
public class MqttCommandService {
    public record Publication(String payload, long expirySeconds) {}
    private final GatewayCommandRepository commands;
    private final GatewayMessageRepository messages;
    private final WorkflowRunRepository runs;
    private final WorkflowStateMachine machine;
    private final WorkflowGraphService graph;
    private final WorkflowContextService context;
    private final WorkflowEventService events;
    private final MqttSettings settings;
    private final MqttContract contract;

    public MqttCommandService(GatewayCommandRepository commands, GatewayMessageRepository messages,
            WorkflowRunRepository runs, WorkflowStateMachine machine, WorkflowGraphService graph,
            WorkflowContextService context, WorkflowEventService events, MqttSettings settings, MqttContract contract) {
        this.commands=commands; this.messages=messages; this.runs=runs; this.machine=machine; this.graph=graph;
        this.context=context; this.events=events; this.settings=settings; this.contract=contract;
    }
    @Transactional(readOnly=true)
    public List<Long> pending() { return commands.mqttPending(PageRequest.of(0, 50)); }

    /** Returns only after its caller's transaction commits. Network publication belongs outside this bean. */
    @Transactional
    public Publication prepare(Long id) { return prepare(id,true); }

    @Transactional
    public Publication prepare(Long id, boolean connected) {
        var c = locked(id);
        if (!"MQTT".equals(c.getTransport()) || !Objects.equals(c.getRobot().getRobotId(), settings.getRobotDatabaseId())
                || !Set.of("QUEUED","DELIVERED").contains(c.getStatus())) return null;
        var step = c.getStepRun();
        var run = step.getTaskRun().getWorkflowRun();
        var now = LocalDateTime.now();
        if (!now.isBefore(c.getExpiresAt())) { expire(c); return null; }
        if (!connected || !"RUNNING".equals(run.getStatus())) return null;
        if (c.getDeliveredAt()!=null && now.isBefore(c.getDeliveredAt().plusSeconds(settings.getRetrySeconds()))) return null;
        if (!Set.of("QUEUED","DISPATCHED").contains(step.getStatus())) return null;
        transition(step, "DISPATCHED");
        if (step.getDispatchedAt()==null) step.setDispatchedAt(now);
        c.setStatus("DELIVERED"); c.setDeliveredAt(now); c.setAttempts(c.getAttempts()+1);
        return new Publication(contract.command(c), Math.max(1, java.time.Duration.between(now,c.getExpiresAt()).toSeconds()));
    }

    /** The caller may publish result ACK only after this transactional proxy returns successfully. */
    @Transactional
    public String receive(JsonNode n) {
        var c = locked(n.path("commandId").asLong());
        var step = c.getStepRun();
        var run = step.getTaskRun().getWorkflowRun();
        if (!"MQTT".equals(c.getTransport()) || !Objects.equals(settings.getRobotDatabaseId(), c.getRobot().getRobotId())
                || !c.getRobot().getRobotId().equals(run.getRobot().getRobotId())
                || n.path("workflowRunId").asLong()!=run.getRunId() || n.path("stepRunId").asLong()!=step.getStepRunId())
            throw new ApiException(HttpStatus.FORBIDDEN, "MQTT_COMMAND_MISMATCH", "Command không thuộc robot/run/step này.");
        boolean result = "STEP_RESULT".equals(n.path("type").asText());
        // One immutable receipt and one immutable terminal result per command, independent of MQTT packet IDs.
        String key = "mqtt:" + (result ? "result:" : "received:") + c.getCommandId();
        String hash = hash(n);
        var prior = messages.findByMessageId(key);
        if (prior.isPresent()) {
            if (!hash.equals(prior.get().getPayloadHash()))
                throw new ApiException(HttpStatus.CONFLICT,"MQTT_RESULT_CONFLICT","Command đã có payload khác.");
            return result ? contract.resultAck(c) : null;
        }
        if ("ACKED".equals(c.getStatus()) && !result) return null; // late receipt cannot regress terminal state
        if (!Set.of("DELIVERED").contains(c.getStatus()) || !Set.of("DISPATCHED","RUNNING","RECONCILING").contains(step.getStatus())
                || !Set.of("RUNNING","RECONCILING").contains(run.getStatus()))
            throw new ApiException(HttpStatus.CONFLICT,"MQTT_STATE_INVALID","Command chưa dispatch hoặc run đã kết thúc.");
        if (!LocalDateTime.now().isBefore(c.getExpiresAt())) { expire(c); return null; }
        var now = LocalDateTime.now();
        if (result) {
            transition(step, n.path("status").asText());
            step.setOutputData(n.path("output").isNull() ? null : n.path("output").toString());
            step.setErrorMessage(n.path("error").isNull() ? null : n.path("error").asText());
            if (step.getStartedAt()==null) step.setStartedAt(step.getDispatchedAt());
            step.setCompletedAt(now); c.setStatus("ACKED"); c.setAckedAt(now);
            context.record(step);
            graph.finishResult(step);
        }
        var m = new GatewayMessage(); m.setMessageId(key); m.setRobot(c.getRobot()); m.setStepRun(step);
        m.setPayloadHash(hash); m.setAckStatus(result ? step.getStatus() : "DISPATCHED"); m.setReceivedAt(now); messages.save(m);
        return result ? contract.resultAck(c) : null;
    }
    private GatewayCommand locked(Long id) {
        var runId = commands.workflowRunId(id).orElseThrow(MqttContract::invalid);
        // Same order for cancel, dispatch and result; also serializes duplicate deliveries across processes.
        runs.lockById(runId).orElseThrow(MqttContract::invalid);
        return commands.lockById(id).orElseThrow(MqttContract::invalid);
    }
    private void expire(GatewayCommand c) {
        c.setStatus("EXPIRED");
        var step = c.getStepRun(); var run = step.getTaskRun().getWorkflowRun();
        boolean unsent="QUEUED".equals(step.getStatus());
        String target=unsent ? "CANCELED" : "RECONCILING";
        transition(step,target);
        if (unsent) {
            var task=step.getTaskRun(); var taskFrom=task.getStatus(); machine.task(taskFrom,"CANCELED"); task.setStatus("CANCELED");
            events.record(run,task,step,"TASK_STATUS_CHANGED",taskFrom,"CANCELED");
            step.setCompletedAt(LocalDateTime.now()); task.setCompletedAt(LocalDateTime.now()); run.setCompletedAt(LocalDateTime.now());
        }
        step.setErrorMessage("MQTT command hết hạn; cần đối soát, không tự thực thi lại.");
        String from = run.getStatus(); machine.workflow(from,target); run.setStatus(target);
        events.record(run,null,step,"RUN_STATUS_CHANGED",from,target);
    }
    private void transition(StepRun step, String to) {
        String from=step.getStatus(); machine.step(from,to); step.setStatus(to);
        if (!from.equals(to)) events.record(step.getTaskRun().getWorkflowRun(),step.getTaskRun(),step,"STEP_STATUS_CHANGED",from,to);
    }
    private String hash(JsonNode n) {
        // Field order is irrelevant; the schema has no nested objects except the single-field output.
        var sorted = new TreeMap<String,JsonNode>(); n.properties().forEach(e->sorted.put(e.getKey(),e.getValue()));
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(sorted.toString().getBytes(StandardCharsets.UTF_8))); }
        catch (Exception e) { throw new IllegalStateException(e); }
    }
}
