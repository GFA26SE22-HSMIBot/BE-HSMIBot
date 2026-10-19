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
public class AlertController {
    private final AlertService service;
    private final CurrentAccountResolver accounts;
    public AlertController(AlertService service, CurrentAccountResolver accounts) { this.service = service; this.accounts = accounts; }
    @Operation(operationId = "listAlerts", summary = "Liệt kê cảnh báo", description = "Yêu cầu Bearer JWT. Chỉ trả cảnh báo có ALERT_RECIPIENT của account hiện tại; hỗ trợ phân trang, sort, lọc type/severity/status/read và khoảng thời gian.")
    @ApiResponses({@ApiResponse(responseCode="200", description="Danh sách cảnh báo", content=@Content(mediaType="application/json", schema=@Schema(implementation=Page.class), examples=@ExampleObject(value="{\"data\":{\"content\":[]}}"))), @ApiResponse(responseCode="400", description="Tham số không hợp lệ", content=@Content(mediaType="application/json", schema=@Schema(implementation=com.hsmibot.common.api.ApiError.class), examples=@ExampleObject(value="{\"code\":\"INVALID_REQUEST\",\"message\":\"Tham số không hợp lệ.\",\"fieldErrors\":{}}")))})
    @GetMapping("/alerts") public Page<AlertResponse> list(Principal p, @RequestHeader(value="X-Account-Id", required=false) Long header,
            @RequestParam(required=false) String type, @RequestParam(required=false) String severity, @RequestParam(required=false) String status,
            @RequestParam(required=false) @DateTimeFormat(iso=DateTimeFormat.ISO.DATE_TIME) LocalDateTime from,
            @RequestParam(required=false) @DateTimeFormat(iso=DateTimeFormat.ISO.DATE_TIME) LocalDateTime to,
            @RequestParam(required=false) Boolean unread, @PageableDefault(sort="createdAt", direction=Sort.Direction.DESC) Pageable page) {
        return service.list(accounts.resolve(p, header), type, severity, status, from, to, unread, page);
    }
    @Operation(operationId="countUnreadAlerts",summary="Đếm cảnh báo chưa đọc",description="Yêu cầu Bearer JWT. Đếm chỉ các ALERT_RECIPIENT thuộc account hiện tại, không đếm cảnh báo của House khác.")
    @ApiResponse(responseCode="200",description="Số lượng chưa đọc",content=@Content(mediaType="application/json",schema=@Schema(implementation=UnreadCountResponse.class),examples=@ExampleObject(value="{\"data\":{\"unreadCount\":3}}")))
    @GetMapping("/alerts/unread-count") public UnreadCountResponse unreadCount(Principal p,@RequestHeader(value="X-Account-Id",required=false) Long header){return new UnreadCountResponse(service.unreadCount(accounts.resolve(p,header)));}
    @Operation(operationId = "getAlert", summary = "Xem chi tiết cảnh báo", description = "Yêu cầu Bearer JWT và quyền nhận cảnh báo. Không tiết lộ cảnh báo thuộc account khác.")
    @ApiResponses({@ApiResponse(responseCode="200", description="Chi tiết cảnh báo", content=@Content(mediaType="application/json", schema=@Schema(implementation=AlertResponse.class), examples=@ExampleObject(value="{\"data\":{\"id\":1,\"title\":\"Smoke detected\"}}"))), @ApiResponse(responseCode="404", description="Không tìm thấy hoặc không có quyền", content=@Content(mediaType="application/json", schema=@Schema(implementation=com.hsmibot.common.api.ApiError.class), examples=@ExampleObject(value="{\"code\":\"NOT_FOUND\",\"message\":\"Alert not found\",\"fieldErrors\":{}}")))})
    @GetMapping("/alerts/{id}") public AlertResponse get(Principal p, @RequestHeader(value="X-Account-Id", required=false) Long header, @PathVariable Long id) { return service.get(accounts.resolve(p, header), id); }
    @Operation(operationId = "markAlertRead", summary = "Đánh dấu cảnh báo đã đọc", description = "Yêu cầu Bearer JWT. Chỉ cập nhật read_at của recipient thuộc account hiện tại; thao tác lặp lại là idempotent.")
    @ApiResponses({@ApiResponse(responseCode="200", description="Cảnh báo đã cập nhật", content=@Content(mediaType="application/json", schema=@Schema(implementation=AlertResponse.class), examples=@ExampleObject(value="{\"data\":{\"id\":1,\"readAt\":\"2026-10-13T10:00:00Z\"}}"))), @ApiResponse(responseCode="404", description="Không tìm thấy hoặc không có quyền", content=@Content(mediaType="application/json", schema=@Schema(implementation=com.hsmibot.common.api.ApiError.class), examples=@ExampleObject(value="{\"code\":\"NOT_FOUND\",\"message\":\"Alert not found\",\"fieldErrors\":{}}")))})
    @PutMapping("/alerts/{id}/read") public AlertResponse read(Principal p, @RequestHeader(value="X-Account-Id", required=false) Long header, @PathVariable Long id) { return service.markRead(accounts.resolve(p, header), id, true); }
    @Operation(operationId = "markAlertUnread", summary = "Đánh dấu cảnh báo chưa đọc", description = "Yêu cầu Bearer JWT. Chỉ xóa read_at của recipient thuộc account hiện tại.")
    @ApiResponses({@ApiResponse(responseCode="200", description="Cảnh báo đã cập nhật", content=@Content(mediaType="application/json", schema=@Schema(implementation=AlertResponse.class), examples=@ExampleObject(value="{\"data\":{\"id\":1,\"readAt\":null}}"))), @ApiResponse(responseCode="404", description="Không tìm thấy hoặc không có quyền", content=@Content(mediaType="application/json", schema=@Schema(implementation=com.hsmibot.common.api.ApiError.class), examples=@ExampleObject(value="{\"code\":\"NOT_FOUND\",\"message\":\"Alert not found\",\"fieldErrors\":{}}")))})
    @DeleteMapping("/alerts/{id}/read") public ResponseEntity<AlertResponse> unread(Principal p, @RequestHeader(value="X-Account-Id", required=false) Long header, @PathVariable Long id) { return ResponseEntity.ok(service.markRead(accounts.resolve(p, header), id, false)); }
    @Operation(operationId = "listNotificationHistory", summary = "Xem lịch sử thông báo", description = "Yêu cầu Bearer JWT. Chỉ trả ALERT_RECIPIENT của account hiện tại; delivery status không được coi là sent nếu chưa có sent_at.")
    @ApiResponses({@ApiResponse(responseCode="200", description="Lịch sử thông báo", content=@Content(mediaType="application/json", schema=@Schema(implementation=Page.class), examples=@ExampleObject(value="{\"data\":{\"content\":[]}}"))), @ApiResponse(responseCode="400", description="Tham số không hợp lệ", content=@Content(mediaType="application/json", schema=@Schema(implementation=com.hsmibot.common.api.ApiError.class), examples=@ExampleObject(value="{\"code\":\"INVALID_REQUEST\",\"message\":\"Tham số không hợp lệ.\",\"fieldErrors\":{}}")))})
    @GetMapping("/notifications") public Page<NotificationResponse> history(Principal p, @RequestHeader(value="X-Account-Id", required=false) Long header,
            @RequestParam(required=false) String status, @RequestParam(required=false) @DateTimeFormat(iso=DateTimeFormat.ISO.DATE_TIME) LocalDateTime from,
            @RequestParam(required=false) @DateTimeFormat(iso=DateTimeFormat.ISO.DATE_TIME) LocalDateTime to, @PageableDefault(sort="sentAt", direction=Sort.Direction.DESC) Pageable page) {
        return service.history(accounts.resolve(p, header), status, from, to, page);
    }
}
