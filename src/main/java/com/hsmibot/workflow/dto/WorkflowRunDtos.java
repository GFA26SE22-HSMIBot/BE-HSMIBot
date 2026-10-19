package com.hsmibot.workflow.dto;
import io.swagger.v3.oas.annotations.media.Schema; import jakarta.validation.constraints.NotNull; import java.time.LocalDateTime; import java.util.*;
public final class WorkflowRunDtos { private WorkflowRunDtos(){}
 @Schema(name="CreateWorkflowRunRequest") public record Create(@NotNull @Schema(example="10") Long robotId) {}
 @Schema(name="WorkflowRunResponse") public record View(Long runId,Long workflowId,Long robotId,String status,LocalDateTime createdAt,LocalDateTime startedAt,LocalDateTime completedAt,String errorMessage,List<TaskView> tasks) {}
 public record TaskView(Long taskRunId,Long workflowTaskId,Integer sequenceNo,String status,LocalDateTime startedAt,LocalDateTime completedAt,String errorMessage,List<StepView> steps) {}
 public record StepView(Long stepRunId,Long taskStepId,Integer attempt,String stepType,String action,String status,String idempotencyKey,LocalDateTime startedAt,LocalDateTime completedAt,String errorMessage) {}
 public record HistoryView(Long historyId,Long workflowRunId,Long taskRunId,Long stepRunId,String eventType,String fromStatus,String toStatus,String payload,LocalDateTime occurredAt) {}
 @Schema(name="CapabilityResponse") public record Capabilities(Long robotId,String catalogVersion,Map<String,List<String>> capabilities,Map<String,String> owners) {}
}
