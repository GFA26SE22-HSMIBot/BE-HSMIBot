package com.hsmibot.workflow.controller;
import com.hsmibot.common.api.ApiResponse;
import com.hsmibot.workflow.dto.WorkflowDtos.Capabilities;
import com.hsmibot.workflow.service.WorkflowService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import io.swagger.v3.oas.annotations.media.*;
import org.springframework.web.bind.annotation.*;
@RestController @RequestMapping(value="/api/workflow-capabilities",produces="application/json")
@Tag(name="Workflow & Mission") @SecurityRequirement(name="bearerAuth")
public class WorkflowCapabilityController {
 private final WorkflowService service;public WorkflowCapabilityController(WorkflowService service){this.service=service;}
 @GetMapping @Operation(operationId="getWorkflowCapabilities",summary="Xem contract Workflow hỗ trợ")
 @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="200",description="Thành công",useReturnTypeSchema=true,content=@Content(mediaType="application/json",examples=@ExampleObject(value="{\"data\":{\"navigate\":{\"actions\":[\"MOVE_TO_POINT\",\"PATROL_ZONE\",\"DOCK\"],\"maxSpeedMps\":0.25}}}")))
 public ApiResponse<Capabilities> get(){return ApiResponse.of(service.capabilities());}
}
