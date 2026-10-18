package com.hsmibot.alert.api;

import com.hsmibot.common.api.ApiResponse;
import com.hsmibot.common.security.CurrentAccountResolver;
import com.hsmibot.alert.service.AlertDistributionService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.ExampleObject;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.web.bind.annotation.*;
import java.security.Principal;

@RestController
@RequestMapping("/api/mission-events")
@Tag(name="Alert, Media & History", description="Phân phối Alert và lịch sử thông báo theo House của Robot.")
@SecurityRequirement(name="bearerAuth")
public class AlertDispatchController {
    private final AlertDistributionService service; private final CurrentAccountResolver accounts;
    public AlertDispatchController(AlertDistributionService service, CurrentAccountResolver accounts){this.service=service;this.accounts=accounts;}

    @Operation(operationId="distributeMissionEventAlert", summary="Phân phối Alert theo House", description="Bearer JWT; xác định House qua MissionEvent → Mission → Robot → House, sau đó chỉ tạo ALERT_RECIPIENT cho HouseMember ACTIVE có Account trong House đó. Không gửi cho Account ngoài House.")
    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="200", description="Đã tạo Alert và recipient theo House", content=@Content(mediaType="application/json", schema=@Schema(implementation=ApiResponse.class), examples=@ExampleObject(value="{\"data\":{\"alertId\":91,\"houseId\":10,\"recipientCount\":3}}")))
    @PostMapping("/{missionEventId}/alert")
    public ApiResponse<AlertDispatchResponse> distribute(Principal principal, @RequestHeader(value="X-Account-Id", required=false) Long header, @PathVariable Long missionEventId){
        return ApiResponse.of(service.distribute(accounts.resolve(principal, header), missionEventId));
    }
}
