package com.hsmibot.mission.api;

import com.hsmibot.common.api.ApiResponse;
import com.hsmibot.common.security.CurrentAccountResolver;
import com.hsmibot.mission.entity.MissionStatus;
import com.hsmibot.mission.service.MissionService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.ExampleObject;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.data.domain.*;
import org.springframework.data.web.PageableDefault;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import java.security.Principal;
import java.time.LocalDateTime;

@RestController @RequestMapping("/api")
@Tag(name="Workflow & Mission", description="Mission, trạng thái, sự kiện và lịch sử vận hành robot.")
@SecurityRequirement(name="bearerAuth")
public class MissionController {
    private final MissionService service; private final CurrentAccountResolver accounts;
    public MissionController(MissionService service, CurrentAccountResolver accounts){this.service=service;this.accounts=accounts;}
    private Long id(Principal p,Long header){return accounts.resolve(p,header);}
    @Operation(operationId="createMission",summary="Tạo Mission",description="Bearer JWT; membership ACTIVE trong House, robot thuộc House. Tạo ở QUEUED và ghi history.")
    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="201",description="Mission đã tạo",content=@Content(mediaType="application/json",schema=@Schema(implementation=ApiResponse.class),examples=@ExampleObject(value="{\"data\":{\"id\":1,\"status\":\"QUEUED\"}}")))
    @PostMapping("/houses/{houseId}/missions") @ResponseStatus(HttpStatus.CREATED)
    public ApiResponse<MissionDtos.View> create(Principal p,@RequestHeader(value="X-Account-Id",required=false) Long header,@PathVariable Long houseId,@Valid @RequestBody MissionDtos.Create body){return ApiResponse.of(service.create(id(p,header),houseId,body));}

    @Operation(operationId="listMissions",summary="Liệt kê Mission",description="Bearer JWT; chỉ Mission thuộc House có membership ACTIVE; lọc status, robotId và thời gian.")
    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="200",description="Danh sách Mission",content=@Content(mediaType="application/json",schema=@Schema(implementation=Page.class),examples=@ExampleObject(value="{\"data\":{\"content\":[]}}")))
    @GetMapping("/houses/{houseId}/missions")
    public Page<MissionDtos.View> list(Principal p,@RequestHeader(value="X-Account-Id",required=false) Long header,@PathVariable Long houseId,@RequestParam(required=false) String status,@RequestParam(required=false) Long robotId,@RequestParam(required=false) @DateTimeFormat(iso=DateTimeFormat.ISO.DATE_TIME) LocalDateTime from,@RequestParam(required=false) @DateTimeFormat(iso=DateTimeFormat.ISO.DATE_TIME) LocalDateTime to,@PageableDefault(sort="createdAt",direction=Sort.Direction.DESC) Pageable page){return service.list(id(p,header),houseId,status,robotId,from,to,page);}

    @Operation(operationId="getMission",summary="Xem Mission",description="Bearer JWT; chỉ xem Mission thuộc House mà account có membership ACTIVE.")
    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="200",description="Mission",content=@Content(mediaType="application/json",schema=@Schema(implementation=ApiResponse.class),examples=@ExampleObject(value="{\"data\":{\"id\":1,\"status\":\"QUEUED\"}}")))
    @GetMapping("/missions/{missionId}") public ApiResponse<MissionDtos.View> get(Principal p,@RequestHeader(value="X-Account-Id",required=false) Long header,@PathVariable Long missionId){return ApiResponse.of(service.view(service.getAccessible(id(p,header),missionId)));}

    @Operation(operationId="startMission",summary="Bắt đầu Mission",description="Bearer JWT; chỉ QUEUED/PAUSED sang RUNNING, ghi history.")
    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="200",description="Mission đã bắt đầu",content=@Content(mediaType="application/json",schema=@Schema(implementation=ApiResponse.class),examples=@ExampleObject(value="{\"data\":{\"id\":1,\"status\":\"RUNNING\"}}")))
    @PostMapping("/missions/{missionId}/start") public ApiResponse<MissionDtos.View> start(Principal p,@RequestHeader(value="X-Account-Id",required=false) Long header,@PathVariable Long missionId){return ApiResponse.of(service.transition(id(p,header),missionId,MissionStatus.RUNNING,null));}

    @Operation(operationId="pauseMission",summary="Tạm dừng Mission",description="Bearer JWT; chỉ RUNNING sang PAUSED và ghi history.")
    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="200",description="Mission đã tạm dừng",content=@Content(mediaType="application/json",schema=@Schema(implementation=ApiResponse.class),examples=@ExampleObject(value="{\"data\":{\"id\":1,\"status\":\"PAUSED\"}}")))
    @PostMapping("/missions/{missionId}/pause") public ApiResponse<MissionDtos.View> pause(Principal p,@RequestHeader(value="X-Account-Id",required=false) Long header,@PathVariable Long missionId){return ApiResponse.of(service.transition(id(p,header),missionId,MissionStatus.PAUSED,null));}

    @Operation(operationId="resumeMission",summary="Tiếp tục Mission",description="Bearer JWT; chỉ PAUSED sang RUNNING và ghi history.")
    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="200",description="Mission đã tiếp tục",content=@Content(mediaType="application/json",schema=@Schema(implementation=ApiResponse.class),examples=@ExampleObject(value="{\"data\":{\"id\":1,\"status\":\"RUNNING\"}}")))
    @PostMapping("/missions/{missionId}/resume") public ApiResponse<MissionDtos.View> resume(Principal p,@RequestHeader(value="X-Account-Id",required=false) Long header,@PathVariable Long missionId){return ApiResponse.of(service.transition(id(p,header),missionId,MissionStatus.RUNNING,null));}

    @Operation(operationId="cancelMission",summary="Hủy Mission",description="Bearer JWT; QUEUED/RUNNING/PAUSED chuyển CANCELLED và ghi lý do/history.")
    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="200",description="Mission đã hủy",content=@Content(mediaType="application/json",schema=@Schema(implementation=ApiResponse.class),examples=@ExampleObject(value="{\"data\":{\"id\":1,\"status\":\"CANCELLED\"}}")))
    @PostMapping("/missions/{missionId}/cancel") public ApiResponse<MissionDtos.View> cancel(Principal p,@RequestHeader(value="X-Account-Id",required=false) Long header,@PathVariable Long missionId,@RequestParam(required=false) String reason){return ApiResponse.of(service.transition(id(p,header),missionId,MissionStatus.CANCELLED,reason));}

    @Operation(operationId="listMissionHistory",summary="Xem lịch sử trạng thái Mission",description="Bearer JWT; history theo occurredAt giảm dần, chỉ membership ACTIVE.")
    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="200",description="Lịch sử trạng thái",content=@Content(mediaType="application/json",schema=@Schema(implementation=Page.class),examples=@ExampleObject(value="{\"data\":{\"content\":[]}}")))
    @GetMapping("/missions/{missionId}/history") public Page<MissionDtos.HistoryView> history(Principal p,@RequestHeader(value="X-Account-Id",required=false) Long header,@PathVariable Long missionId,@PageableDefault(sort="occurredAt",direction=Sort.Direction.DESC) Pageable page){return service.history(id(p,header),missionId,page);}

    @Operation(operationId="recordMissionEvent",summary="Ghi nhận sự kiện Mission",description="Bearer JWT cho local integration; idempotencyKey chống ghi trùng khi robot retry; zone phải thuộc cùng House.")
    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="201",description="Event đã ghi nhận",content=@Content(mediaType="application/json",schema=@Schema(implementation=ApiResponse.class),examples=@ExampleObject(value="{\"data\":{\"id\":1,\"eventType\":\"WAYPOINT_REACHED\"}}")))
    @PostMapping("/missions/{missionId}/events") @ResponseStatus(HttpStatus.CREATED) public ApiResponse<MissionDtos.EventView> event(Principal p,@RequestHeader(value="X-Account-Id",required=false) Long header,@PathVariable Long missionId,@Valid @RequestBody MissionDtos.Event body){return ApiResponse.of(service.appendEvent(id(p,header),missionId,body));}

    @Operation(operationId="listMissionEvents",summary="Lọc lịch sử sự kiện Mission",description="Bearer JWT; lọc theo House, eventType và khoảng thời gian [from,to).")
    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="200",description="Lịch sử event",content=@Content(mediaType="application/json",schema=@Schema(implementation=Page.class),examples=@ExampleObject(value="{\"data\":{\"content\":[]}}")))
    @GetMapping("/houses/{houseId}/mission-events") public Page<MissionDtos.EventView> events(Principal p,@RequestHeader(value="X-Account-Id",required=false) Long header,@PathVariable Long houseId,@RequestParam(required=false) String eventType,@RequestParam(required=false) @DateTimeFormat(iso=DateTimeFormat.ISO.DATE_TIME) LocalDateTime from,@RequestParam(required=false) @DateTimeFormat(iso=DateTimeFormat.ISO.DATE_TIME) LocalDateTime to,@PageableDefault(sort="occurredAt",direction=Sort.Direction.DESC) Pageable page){return service.eventList(id(p,header),houseId,eventType,from,to,page);}
}
