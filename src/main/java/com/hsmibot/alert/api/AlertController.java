package com.hsmibot.alert.api;

import com.hsmibot.alert.service.AlertService;
import org.springframework.data.domain.*;
import org.springframework.data.web.PageableDefault;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import java.security.Principal;
import java.time.LocalDateTime;
import com.hsmibot.common.security.CurrentAccountResolver;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.enums.SecuritySchemeType;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.ExampleObject;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;

@RestController
@RequestMapping("/api")
@Tag(name = "Alert, Media & History", description = "Cảnh báo và lịch sử thông báo của người dùng đã xác thực.")
@SecurityRequirement(name = "bearerAuth")
@io.swagger.v3.oas.annotations.responses.ApiResponses({
 @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="401",description="Thiếu hoặc sai JWT",content=@Content(mediaType="application/json",schema=@Schema(implementation=com.hsmibot.common.api.ApiError.class),examples=@ExampleObject(value="{\"code\":\"UNAUTHORIZED\",\"message\":\"Vui lòng đăng nhập lại.\",\"fieldErrors\":{}}"))),
 @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="403",description="ADMIN bị chặn; cần membership ACTIVE, quyền OWNER khi ghi metadata/phân phối Alert, chính sách House cho MEMBER khi đọc",content=@Content(mediaType="application/json",schema=@Schema(implementation=com.hsmibot.common.api.ApiError.class),examples=@ExampleObject(value="{\"code\":\"HOUSE_POLICY_DENIED\",\"message\":\"Chính sách House không cho phép thao tác này.\",\"fieldErrors\":{}}")))
})
public class AlertController {
    private final AlertService service;
    private final com.hsmibot.mission.emergency.FireEmergencyResolveService resolution;
    private final CurrentAccountResolver accounts;
    public AlertController(AlertService service,
                           com.hsmibot.mission.emergency.FireEmergencyResolveService resolution,
                           CurrentAccountResolver accounts) {
        this.service = service;
        this.resolution = resolution;
        this.accounts = accounts;
    }
    @Operation(operationId = "listAlerts", summary = "Liệt kê cảnh báo")
    @ApiResponses({@ApiResponse(responseCode="200", description="Danh sách cảnh báo", content=@Content(mediaType="application/json", schema=@Schema(implementation=Page.class), examples=@ExampleObject(value="{\"data\":{\"content\":[]}}"))), @ApiResponse(responseCode="400", description="Tham số không hợp lệ", content=@Content(mediaType="application/json", schema=@Schema(implementation=com.hsmibot.common.api.ApiError.class), examples=@ExampleObject(value="{\"code\":\"INVALID_REQUEST\",\"message\":\"Tham số không hợp lệ.\",\"fieldErrors\":{}}")))})
    @GetMapping("/alerts") public Page<AlertResponse> list(@io.swagger.v3.oas.annotations.Parameter(hidden=true) Principal p, @io.swagger.v3.oas.annotations.Parameter(hidden=true) @RequestHeader(value="X-Account-Id", required=false) Long header,
            @Parameter(description = "ID ngôi nhà cần lọc cảnh báo", required = false) @RequestParam(required=false) Long houseId,
            @RequestParam(required=false) String type, @RequestParam(required=false) String severity, @RequestParam(required=false) String status,
            @RequestParam(required=false) @DateTimeFormat(iso=DateTimeFormat.ISO.DATE_TIME) LocalDateTime from,
            @RequestParam(required=false) @DateTimeFormat(iso=DateTimeFormat.ISO.DATE_TIME) LocalDateTime to,
            @RequestParam(required=false) Boolean unread, @PageableDefault(sort="createdAt", direction=Sort.Direction.DESC) Pageable page) {
        return service.list(accounts.resolve(p, header), houseId, type, severity, status, from, to, unread, page);
    }
    @Operation(operationId="countUnreadAlerts",summary="Đếm cảnh báo chưa đọc",description="Yêu cầu Bearer JWT. Đếm chỉ các ALERT_RECIPIENT thuộc account hiện tại, không đếm cảnh báo của House khác.")
    @ApiResponse(responseCode="200",description="Số lượng chưa đọc",content=@Content(mediaType="application/json",schema=@Schema(implementation=UnreadCountResponse.class),examples=@ExampleObject(value="{\"data\":{\"unreadCount\":3}}")))
    @GetMapping("/alerts/unread-count") public UnreadCountResponse unreadCount(Principal p,@RequestHeader(value="X-Account-Id",required=false) Long header){return new UnreadCountResponse(service.unreadCount(accounts.resolve(p,header)));}
    @Operation(operationId = "getAlert", summary = "Xem chi tiết cảnh báo", description = "Yêu cầu Bearer JWT và quyền nhận cảnh báo. Không tiết lộ cảnh báo thuộc account khác.")
    @ApiResponses({@ApiResponse(responseCode="200", description="Chi tiết cảnh báo", content=@Content(mediaType="application/json", schema=@Schema(implementation=AlertResponse.class), examples=@ExampleObject(value="{\"data\":{\"id\":1,\"title\":\"Smoke detected\"}}"))), @ApiResponse(responseCode="404", description="Không tìm thấy hoặc không có quyền", content=@Content(mediaType="application/json", schema=@Schema(implementation=com.hsmibot.common.api.ApiError.class), examples=@ExampleObject(value="{\"code\":\"NOT_FOUND\",\"message\":\"Alert not found\",\"fieldErrors\":{}}")))})
    @GetMapping("/alerts/{id}") public AlertResponse get(@io.swagger.v3.oas.annotations.Parameter(hidden=true) Principal p, @io.swagger.v3.oas.annotations.Parameter(hidden=true) @RequestHeader(value="X-Account-Id", required=false) Long header, @PathVariable Long id) { return service.get(accounts.resolve(p, header), id); }
    @Operation(operationId = "markAlertRead", summary = "Đánh dấu cảnh báo đã đọc")
    @ApiResponses({@ApiResponse(responseCode="200", description="Cảnh báo đã cập nhật", content=@Content(mediaType="application/json", schema=@Schema(implementation=AlertResponse.class), examples=@ExampleObject(value="{\"data\":{\"id\":1,\"readAt\":\"2026-10-13T10:00:00Z\"}}"))), @ApiResponse(responseCode="404", description="Không tìm thấy hoặc không có quyền", content=@Content(mediaType="application/json", schema=@Schema(implementation=com.hsmibot.common.api.ApiError.class), examples=@ExampleObject(value="{\"code\":\"NOT_FOUND\",\"message\":\"Alert not found\",\"fieldErrors\":{}}")))})
    @PutMapping("/alerts/{id}/read") public AlertResponse read(@io.swagger.v3.oas.annotations.Parameter(hidden=true) Principal p, @io.swagger.v3.oas.annotations.Parameter(hidden=true) @RequestHeader(value="X-Account-Id", required=false) Long header, @PathVariable Long id) { return service.markRead(accounts.resolve(p, header), id, true); }
    @Operation(operationId = "resolveFireAlert", summary = "OWNER xác nhận đã xử lý sự cố FIRE",
            description = "Chỉ OWNER. Đặt Alert RESOLVED và kích hoạt automatic resume/unlock emergency nếu đủ điều kiện.")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "Đã resolve (hoặc dedupe)"),
            @ApiResponse(responseCode = "403", description = "Không phải OWNER", content = @Content(mediaType = "application/json", schema = @Schema(implementation = com.hsmibot.common.api.ApiError.class))),
            @ApiResponse(responseCode = "409", description = "Không phải FIRE", content = @Content(mediaType = "application/json", schema = @Schema(implementation = com.hsmibot.common.api.ApiError.class)))
    })
    @PutMapping("/alerts/{id}/resolve")
    public AlertResponse resolveFire(
            @io.swagger.v3.oas.annotations.Parameter(hidden = true) Principal p,
            @io.swagger.v3.oas.annotations.Parameter(hidden = true) @RequestHeader(value = "X-Account-Id", required = false) Long header,
            @PathVariable Long id) {
        var alert = resolution.resolveFire(accounts.resolve(p, header), id);
        return service.get(accounts.resolve(p, header), alert.getAlertId());
    }
    @Operation(operationId = "markAlertUnread", summary = "Đánh dấu cảnh báo chưa đọc")
    @ApiResponses({@ApiResponse(responseCode="200", description="Cảnh báo đã cập nhật", content=@Content(mediaType="application/json", schema=@Schema(implementation=AlertResponse.class), examples=@ExampleObject(value="{\"data\":{\"id\":1,\"readAt\":null}}"))), @ApiResponse(responseCode="404", description="Không tìm thấy hoặc không có quyền", content=@Content(mediaType="application/json", schema=@Schema(implementation=com.hsmibot.common.api.ApiError.class), examples=@ExampleObject(value="{\"code\":\"NOT_FOUND\",\"message\":\"Alert not found\",\"fieldErrors\":{}}")))})
    @DeleteMapping("/alerts/{id}/read") public ResponseEntity<AlertResponse> unread(@io.swagger.v3.oas.annotations.Parameter(hidden=true) Principal p, @io.swagger.v3.oas.annotations.Parameter(hidden=true) @RequestHeader(value="X-Account-Id", required=false) Long header, @PathVariable Long id) { return ResponseEntity.ok(service.markRead(accounts.resolve(p, header), id, false)); }
    @Operation(operationId = "markAllAlertsRead", summary = "Đánh dấu tất cả cảnh báo đã đọc")
    @ApiResponse(responseCode = "200", description = "Số lượng cảnh báo đã đánh dấu đọc", content = @Content(mediaType = "application/json", examples = @ExampleObject(value = "{\"markedCount\":5}")))
    @PutMapping("/alerts/read-all")
    public java.util.Map<String, Integer> readAll(
            @io.swagger.v3.oas.annotations.Parameter(hidden = true) Principal p,
            @io.swagger.v3.oas.annotations.Parameter(hidden = true) @RequestHeader(value = "X-Account-Id", required = false) Long header,
            @Parameter(description = "ID ngôi nhà cần đánh dấu đã đọc toàn bộ", required = false) @RequestParam(required = false) Long houseId) {
        return java.util.Map.of("markedCount", service.markAllRead(accounts.resolve(p, header), houseId));
    }
    @Operation(operationId = "unlinkAlertEvidence", summary = "Gỡ bằng chứng khỏi cảnh báo", description = "Chỉ xóa liên kết giữa cảnh báo và media trong alert_evidence; không xóa file Media vật lý.")
    @ApiResponses({@ApiResponse(responseCode = "204", description = "Đã gỡ liên kết thành công"), @ApiResponse(responseCode = "404", description = "Không tìm thấy cảnh báo hoặc liên kết bằng chứng", content = @Content(mediaType = "application/json", schema = @Schema(implementation = com.hsmibot.common.api.ApiError.class)))})
    @DeleteMapping("/alerts/{id}/evidence/{mediaId}")
    public ResponseEntity<Void> unlinkEvidence(@io.swagger.v3.oas.annotations.Parameter(hidden = true) Principal p, @io.swagger.v3.oas.annotations.Parameter(hidden = true) @RequestHeader(value = "X-Account-Id", required = false) Long header, @PathVariable Long id, @PathVariable Long mediaId) {
        service.unlinkEvidence(accounts.resolve(p, header), id, mediaId);
        return ResponseEntity.noContent().build();
    }
    @Operation(operationId = "listNotificationHistory", summary = "Xem lịch sử thông báo")
    @ApiResponses({@ApiResponse(responseCode="200", description="Lịch sử thông báo", content=@Content(mediaType="application/json", schema=@Schema(implementation=Page.class), examples=@ExampleObject(value="{\"data\":{\"content\":[]}}"))), @ApiResponse(responseCode="400", description="Tham số không hợp lệ", content=@Content(mediaType="application/json", schema=@Schema(implementation=com.hsmibot.common.api.ApiError.class), examples=@ExampleObject(value="{\"code\":\"INVALID_REQUEST\",\"message\":\"Tham số không hợp lệ.\",\"fieldErrors\":{}}")))})
    @GetMapping("/notifications") public Page<NotificationResponse> history(@io.swagger.v3.oas.annotations.Parameter(hidden=true) Principal p, @io.swagger.v3.oas.annotations.Parameter(hidden=true) @RequestHeader(value="X-Account-Id", required=false) Long header,
            @Parameter(description = "ID ngôi nhà cần lọc lịch sử thông báo", required = false) @RequestParam(required=false) Long houseId,
            @RequestParam(required=false) String status, @RequestParam(required=false) @DateTimeFormat(iso=DateTimeFormat.ISO.DATE_TIME) LocalDateTime from,
            @RequestParam(required=false) @DateTimeFormat(iso=DateTimeFormat.ISO.DATE_TIME) LocalDateTime to, @PageableDefault(sort="sentAt", direction=Sort.Direction.DESC) Pageable page) {
        return service.history(accounts.resolve(p, header), houseId, status, from, to, page);
    }
}
