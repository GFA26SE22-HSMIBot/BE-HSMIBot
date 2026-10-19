package com.hsmibot.workflow;

import com.hsmibot.common.api.ApiException;
import com.hsmibot.robot.entity.Robot;
import com.hsmibot.workflow.dto.GatewayDtos.Ack;
import com.hsmibot.workflow.entity.*;
import com.hsmibot.workflow.repository.*;
import com.hsmibot.workflow.service.*;
import org.junit.jupiter.api.Test;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.LocalDateTime;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class RobotGatewayServiceTest {
    private RobotGatewayService service(StepRunRepository s, GatewayMessageRepository m, GatewayCommandRepository c) { return new RobotGatewayService(s,m,c,new WorkflowStateMachine(),mock(WorkflowRunRepository.class),mock(TaskRunRepository.class),"secret"); }
    private StepRun step(String status) { var robot=new Robot(); robot.setRobotId(7L); var wr=new WorkflowRun(); wr.setRobot(robot); var tr=new TaskRun(); tr.setWorkflowRun(wr); var step=new StepRun(); step.setStepRunId(8L); step.setTaskRun(tr); step.setStatus(status); return step; }
    private static String hash(String s) { try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8))); } catch(Exception e) { throw new RuntimeException(e); } }
    @Test void sameMessageIdIsDeduped() { var s=mock(StepRunRepository.class); var m=mock(GatewayMessageRepository.class); var c=mock(GatewayCommandRepository.class); when(s.findById(8L)).thenReturn(Optional.of(step("RUNNING"))); var prior=new GatewayMessage(); prior.setAckStatus("SUCCEEDED"); prior.setPayloadHash(hash("RESULT|SUCCEEDED|||")); when(m.findByMessageId("m1")).thenReturn(Optional.of(prior)); assertTrue(service(s,m,c).ack(7L,8L,new Ack("m1","SUCCEEDED",null,null),"secret").duplicate()); verify(s,never()).save(any()); }
    @Test void sameMessageIdWithDifferentPayloadIsRejected() { var s=mock(StepRunRepository.class); var m=mock(GatewayMessageRepository.class); var c=mock(GatewayCommandRepository.class); when(s.findById(8L)).thenReturn(Optional.of(step("RUNNING"))); var prior=new GatewayMessage(); prior.setPayloadHash(hash("RESULT|SUCCEEDED|||")); when(m.findByMessageId("m1")).thenReturn(Optional.of(prior)); var ex=assertThrows(ApiException.class,()->service(s,m,c).ack(7L,8L,new Ack("m1","SUCCEEDED","different",null),"secret")); assertEquals("GATEWAY_MESSAGE_CONFLICT",ex.code()); }
    @Test void receivedAckDoesNotCompleteStep() { var s=mock(StepRunRepository.class); var m=mock(GatewayMessageRepository.class); var c=mock(GatewayCommandRepository.class); var step=step("QUEUED"); when(s.findById(8L)).thenReturn(Optional.of(step)); when(m.findByMessageId("m1")).thenReturn(Optional.empty()); when(c.findByStepRunStepRunId(8L)).thenReturn(Optional.empty()); var result=service(s,m,c).ack(7L,8L,new Ack("m1","DISPATCHED",null,null),"secret","RECEIVED"); assertEquals("DISPATCHED",result.status()); assertEquals("DISPATCHED",step.getStatus()); verify(c,never()).save(any()); }
    @Test void expiredResultMovesStepToReconcilingAndIsNotRetried() { var s=mock(StepRunRepository.class); var m=mock(GatewayMessageRepository.class); var c=mock(GatewayCommandRepository.class); var step=step("DISPATCHED"); var command=new GatewayCommand(); command.setStatus("DELIVERED"); command.setExpiresAt(LocalDateTime.now().minusSeconds(1)); when(s.findById(8L)).thenReturn(Optional.of(step)); when(m.findByMessageId("late")).thenReturn(Optional.empty()); when(c.findByStepRunStepRunId(8L)).thenReturn(Optional.of(command)); var ex=assertThrows(ApiException.class,()->service(s,m,c).ack(7L,8L,new Ack("late","SUCCEEDED",null,null),"secret")); assertEquals("LATE_GATEWAY_RESULT",ex.code()); assertEquals("RECONCILING",step.getStatus()); assertEquals("EXPIRED",command.getStatus()); }
    @Test void deliveredCommandIsNotRedeliveredAfterRobotRestart() { var s=mock(StepRunRepository.class); var m=mock(GatewayMessageRepository.class); var c=mock(GatewayCommandRepository.class); var step=step("QUEUED"); var command=new GatewayCommand(); command.setCommandId(1L); command.setStepRun(step); command.setAction("MOVE"); command.setCommandKey("k"); command.setStatus("QUEUED"); command.setExpiresAt(LocalDateTime.now().plusMinutes(5)); when(c.poll(eq(7L),any(),any())).thenReturn(List.of(command)).thenReturn(List.of()); var x=service(s,m,c); assertEquals(1,x.poll(7L,10,"secret").size()); assertTrue(x.poll(7L,10,"secret").isEmpty()); assertEquals("DELIVERED",command.getStatus()); assertEquals("DISPATCHED",step.getStatus()); }
    @Test void rejectsWrongSecret() { var x=service(mock(StepRunRepository.class),mock(GatewayMessageRepository.class),mock(GatewayCommandRepository.class)); assertThrows(ApiException.class,()->x.ack(7L,8L,new Ack("m1","SUCCEEDED",null,null),"bad")); }
}
