package com.hsmibot.workflow.dto;

import com.hsmibot.workflow.entity.*;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.*;
import java.time.LocalDateTime;
import java.util.*;

public final class WorkflowDtos {
 private WorkflowDtos() {}
 @Schema(name="WorkflowRequest")
 public record WorkflowWrite(
   @NotBlank @Size(max=255) @Schema(example="Tuần tra ban đêm") String name,
   @Size(max=2000) String description,
   @NotNull Boolean template,
   @NotNull @Schema(description="Contract JSON object, tối đa 32 KiB") Map<String,Object> variableContract,
   @Positive @Schema(description=MAP_ID,example="101",nullable=true) Long mapId) {
   public WorkflowWrite { name=trim(name); }
   public WorkflowWrite(String name,String description,Boolean template,Map<String,Object> variableContract){this(name,description,template,variableContract,null);}
 }
 static final String MAP_ID="Map của House mà các Step NAVIGATE dùng (endpointKey/zoneKey chỉ tra trên Map này). Bỏ trống: giữ Map hiện có; Workflow có Step NAVIGATE mặc định gắn Map đang dùng của House (khi tạo/cập nhật và khi kích hoạt). Mission chỉ chạy khi Map này là Map đang dùng (409 WORKFLOW_MAP_NOT_ACTIVE)";
 @Schema(name="WorkflowCompositeTaskRequest")
 public record CompositeTaskWrite(
   @NotBlank @Size(max=255) String name,
   @Size(max=64) String taskType,
   @Size(max=2000) String description,
   Boolean required,
   DefinitionStatus status,
   List<StepWrite> steps) {
   public CompositeTaskWrite { name=trim(name); taskType=trim(taskType); }
 }
 @Schema(name="WorkflowCompositeRequest")
 public record WorkflowCompositeWrite(
   @NotBlank @Size(max=255) @Schema(example="Tuần tra ban đêm") String name,
   @Size(max=2000) String description,
   Boolean template,
   Boolean activateNow,
   Map<String,Object> variableContract,
   List<CompositeTaskWrite> tasks,
   List<StepWrite> steps,
   @Positive @Schema(description=MAP_ID,example="101",nullable=true) Long mapId) {
   public WorkflowCompositeWrite { name=trim(name); }
   public WorkflowCompositeWrite(String name,String description,Boolean template,Boolean activateNow,Map<String,Object> variableContract,
     List<CompositeTaskWrite> tasks,List<StepWrite> steps){this(name,description,template,activateNow,variableContract,tasks,steps,null);}
 }
 @Schema(name="WorkflowTaskRequest")
 public record TaskWrite(
   @NotBlank @Size(max=255) String name,
   @Size(max=64) String taskType,
   @Size(max=2000) String description,
   @NotNull Boolean required,
   @NotNull DefinitionStatus status) {
   public TaskWrite { name=trim(name); taskType=trim(taskType); }
 }
 @Schema(name="WorkflowStepRequest")
 public record StepWrite(
   @NotBlank @Size(max=255) String name,
   @NotBlank @Size(max=64) @Schema(example="NAVIGATE") String stepType,
   @NotBlank @Size(max=64) @Schema(example="MOVE_TO_POINT") String action,
   @Size(max=2000) String description,
   @Positive Integer timeoutSeconds,
   @PositiveOrZero Integer retryCount,
   @PositiveOrZero Integer retryDelaySeconds,
   @NotNull DefinitionStatus status,
   @NotNull @Schema(description="Cấu hình action; JSON object tối đa 16 KiB") Map<String,Object> staticConfig,
   @NotNull @Schema(description="Input contract; JSON object tối đa 32 KiB") Map<String,Object> inputContract,
   @NotNull @Schema(description="Output mapping; JSON object tối đa 16 KiB") Map<String,Object> outputMapping) {
   public StepWrite { name=trim(name); stepType=upper(stepType); action=upper(action); }
 }
 @Schema(name="WorkflowOrderRequest")
 public record OrderWrite(@NotNull @Size(max=1000) List<@NotNull @Positive Long> ids) {}
 public record ValidationIssue(String path,String code,String message) {}
 public record ValidationView(boolean valid,List<ValidationIssue> issues) {}
 public record StepView(Long stepId,String name,String stepType,String action,String description,Integer sequenceNo,
   Integer timeoutSeconds,Integer retryCount,Integer retryDelaySeconds,DefinitionStatus status,
   Map<String,Object> staticConfig,Map<String,Object> inputContract,Map<String,Object> outputMapping) {}
 public record TaskView(Long taskId,String name,String taskType,String description,Integer sequenceNo,Boolean required,
   DefinitionStatus status,List<StepView> steps) {}
 public record WorkflowView(Long workflowId,Long houseId,UUID workflowKey,Integer versionNo,Long previousWorkflowId,
   String name,String description,WorkflowStatus status,Boolean template,
   Map<String,Object> variableContract,Long createdByAccountId,Long updatedByAccountId,
   LocalDateTime createdAt,LocalDateTime updatedAt,List<TaskView> tasks,
   @Schema(description="Map gắn với Workflow; null với Workflow không có Step NAVIGATE hoặc chưa gắn",example="101",nullable=true) Long mapId) {}
 public record PageView<T>(List<T> items,int page,int size,long totalElements,int totalPages) {}
 public record Deleted(Long id) {}
 public record Capabilities(Map<String,Object> navigate,List<String> variableTypes,List<String> inputSources,List<String> outputScopes, String executionContractVersion, List<com.hsmibot.workflow.service.StepCapabilityRegistry.Capability> actions) {}
 private static String trim(String s){return s==null?null:s.strip();}
 private static String upper(String s){return s==null?null:s.strip().toUpperCase(Locale.ROOT);}
}
