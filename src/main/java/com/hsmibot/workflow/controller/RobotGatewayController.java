package com.hsmibot.workflow.controller;

import com.hsmibot.common.api.*;
import com.hsmibot.workflow.dto.GatewayDtos.*;
import com.hsmibot.workflow.dto.GatewayCommandDtos;
import com.hsmibot.workflow.service.RobotGatewayService;
import io.swagger.v3.oas.annotations.*;
import io.swagger.v3.oas.annotations.media.*;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirements;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping(value="/api/gateway",produces="application/json")
@Tag(name="Workflow & Mission")
@SecurityRequirements
public class RobotGatewayController {
    private final RobotGatewayService service;
    public RobotGatewayController(RobotGatewayService service) { this.service=service; }

    @Operation(operationId="pollRobotCommands",summary="Lấy lệnh HTTP chờ cho robot")
    @ApiResponses({
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="200",description="Chỉ command transport HTTP chưa hết hạn; MQTT luôn bị loại. Nhận một lần chuyển DISPATCHED.",useReturnTypeSchema=true,content=@Content(examples=@ExampleObject(value="{\"data\":[]}"))),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="400",description="robotId hoặc limit không phải số",content=@Content(schema=@Schema(implementation=ApiError.class),examples=@ExampleObject(value="{\"code\":\"INVALID_REQUEST\",\"message\":\"Tham số yêu cầu không hợp lệ.\",\"fieldErrors\":{}}"))),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="401",description="Shared secret sai hoặc chưa cấu hình; không dùng Bearer",content=@Content(schema=@Schema(implementation=ApiError.class),examples=@ExampleObject(value="{\"code\":\"GATEWAY_UNAUTHORIZED\",\"message\":\"Robot Gateway credential không hợp lệ.\",\"fieldErrors\":{}}")))
    })
    @GetMapping("/robots/{robotId}/commands")
    public ApiResponse<java.util.List<GatewayCommandDtos>> poll(
            @Parameter(description="ID robot trong DB",required=true) @PathVariable Long robotId,
            @Parameter(description="Shared secret HTTP Gateway cấu hình trên backend; không phải JWT",required=true) @RequestHeader("X-Robot-Gateway-Key") String key,
            @Parameter(description="Mặc định 10; giá trị số được giới hạn về 1..50") @RequestParam(defaultValue="10") int limit) {
        return ApiResponse.of(service.poll(robotId,limit,key));
    }

    @Operation(operationId="ackRobotStepRun",summary="Ghi ACK hoặc kết quả lệnh HTTP")
    @ApiResponses({
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="200",description="Đã ghi hoặc dedupe messageId cùng payload",useReturnTypeSchema=true,content=@Content(examples=@ExampleObject(value="{\"data\":{\"messageId\":\"msg-robot-001\",\"stepRunId\":501,\"status\":\"SUCCEEDED\",\"duplicate\":false}}"))),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="400",description="Validation/ACK type/status không hợp lệ",content=@Content(schema=@Schema(implementation=ApiError.class),examples=@ExampleObject(value="{\"code\":\"INVALID_GATEWAY_ACK_TYPE\",\"message\":\"X-Gateway-Ack-Type phải là RECEIVED hoặc RESULT.\",\"fieldErrors\":{}}"))),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="401",description="Shared secret không hợp lệ",content=@Content(schema=@Schema(implementation=ApiError.class),examples=@ExampleObject(value="{\"code\":\"GATEWAY_UNAUTHORIZED\",\"message\":\"Robot Gateway credential không hợp lệ.\",\"fieldErrors\":{}}"))),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="403",description="Step thuộc robot khác",content=@Content(schema=@Schema(implementation=ApiError.class),examples=@ExampleObject(value="{\"code\":\"GATEWAY_ROBOT_MISMATCH\",\"message\":\"Step Run không thuộc robot này.\",\"fieldErrors\":{}}"))),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="404",description="Step không tồn tại",content=@Content(schema=@Schema(implementation=ApiError.class),examples=@ExampleObject(value="{\"code\":\"STEP_RUN_NOT_FOUND\",\"message\":\"Không tìm thấy Step Run.\",\"fieldErrors\":{}}"))),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="409",description="Command thuộc MQTT, messageId xung đột, transition không hợp lệ hoặc kết quả trễ",content=@Content(schema=@Schema(implementation=ApiError.class),examples=@ExampleObject(value="{\"code\":\"GATEWAY_TRANSPORT_MISMATCH\",\"message\":\"Command thuộc MQTT; HTTP ACK không được phép.\",\"fieldErrors\":{}}")))
    })
    @PostMapping("/robots/{robotId}/step-runs/{stepRunId}/ack")
    public ApiResponse<AckResponse> ack(
            @Parameter(description="ID robot trong DB",required=true) @PathVariable Long robotId,
            @Parameter(description="ID StepRun thuộc robot",required=true) @PathVariable Long stepRunId,
            @Parameter(description="Shared secret HTTP Gateway",required=true) @RequestHeader("X-Robot-Gateway-Key") String key,
            @Parameter(description="RECEIVED: status DISPATCHED, chỉ xác nhận nhận lệnh. RESULT (mặc định): RUNNING/SUCCEEDED/FAILED/CANCELED.",schema=@Schema(allowableValues={"RECEIVED","RESULT"},defaultValue="RESULT")) @RequestHeader(value="X-Gateway-Ack-Type",defaultValue="RESULT") String type,
            @Valid @RequestBody Ack body) {
        return ApiResponse.of(service.ack(robotId,stepRunId,body,key,type));
    }
}
