package com.hsmibot.workflow.controller;

import com.hsmibot.house.service.HouseAccess;
import com.hsmibot.workflow.repository.WorkflowEventOutboxRepository;
import com.hsmibot.workflow.service.WorkflowSseHub;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.media.ExampleObject;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.http.MediaType;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

@RestController @RequestMapping("/api") @Tag(name="Workflow & Mission",description="Realtime trạng thái Workflow theo House.") @SecurityRequirement(name="bearerAuth")
public class WorkflowSseController {
    private final HouseAccess access; private final WorkflowSseHub hub;
    public WorkflowSseController(HouseAccess access,WorkflowSseHub hub){this.access=access;this.hub=hub;}
    @Operation(operationId="streamWorkflowEvents",summary="Theo dõi realtime Workflow",description="JWT bắt buộc. Account phải là thành viên ACTIVE của House. Last-Event-ID dùng để nhận lại các event đã bỏ lỡ khi reconnect.")
    @io.swagger.v3.oas.annotations.responses.ApiResponses({@io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="200",description="SSE stream các event trạng thái",content=@Content(mediaType="text/event-stream",schema=@Schema(type="string"))),@io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="403",description="Account không thuộc House",content=@Content(mediaType="application/json",schema=@Schema(implementation=com.hsmibot.common.api.ApiError.class),examples=@ExampleObject(value="{\"code\":\"FORBIDDEN\",\"message\":\"Account không thuộc House\",\"fieldErrors\":{}}")))})
    @GetMapping(value="/houses/{houseId}/workflow-events",produces=MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter stream(@AuthenticationPrincipal Jwt jwt,@PathVariable Long houseId,@RequestHeader(value="Last-Event-ID",required=false) String lastEventId){Long accountId=Long.valueOf(jwt.getSubject());access.member(accountId,houseId);Long after=null;try{if(lastEventId!=null&&!lastEventId.isBlank())after=Long.valueOf(lastEventId);}catch(NumberFormatException ignored){}return hub.subscribe(accountId,houseId,after);}
}
