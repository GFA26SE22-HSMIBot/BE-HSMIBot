package com.hsmibot.media.api;

import com.hsmibot.media.service.MediaService;
import org.springframework.web.bind.annotation.*;
import jakarta.validation.Valid;
import java.security.Principal;
import java.util.List;
import com.hsmibot.common.security.CurrentAccountResolver;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.ExampleObject;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;

@RestController
@RequestMapping("/api/media")
@Tag(name = "Alert, Media & History", description = "Metadata media liên kết với alert hoặc mission event.")
@SecurityRequirement(name = "bearerAuth")
@io.swagger.v3.oas.annotations.responses.ApiResponses({
 @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="401",description="Thiếu hoặc sai JWT",content=@Content(mediaType="application/json",schema=@Schema(implementation=com.hsmibot.common.api.ApiError.class),examples=@ExampleObject(value="{\"code\":\"UNAUTHORIZED\",\"message\":\"Vui lòng đăng nhập lại.\",\"fieldErrors\":{}}"))),
 @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="403",description="ADMIN bị chặn; cần membership ACTIVE, quyền OWNER khi ghi metadata/phân phối Alert, chính sách House cho MEMBER khi đọc",content=@Content(mediaType="application/json",schema=@Schema(implementation=com.hsmibot.common.api.ApiError.class),examples=@ExampleObject(value="{\"code\":\"HOUSE_POLICY_DENIED\",\"message\":\"Chính sách House không cho phép thao tác này.\",\"fieldErrors\":{}}")))
})
public class MediaController {
    private final MediaService service;
    private final CurrentAccountResolver accounts;
    public MediaController(MediaService service, CurrentAccountResolver accounts) { this.service = service; this.accounts = accounts; }
    @Operation(operationId = "listMediaByAlert", summary = "Liệt kê media của cảnh báo")
    @ApiResponses({@ApiResponse(responseCode="200", description="Danh sách metadata", content=@Content(mediaType="application/json", schema=@Schema(implementation=MediaResponse.class), examples=@ExampleObject(value="{\"data\":[]}"))), @ApiResponse(responseCode="404", description="Không tìm thấy hoặc không có quyền", content=@Content(mediaType="application/json", schema=@Schema(implementation=com.hsmibot.common.api.ApiError.class), examples=@ExampleObject(value="{\"code\":\"NOT_FOUND\",\"message\":\"Alert not found\",\"fieldErrors\":{}}")))})
    @GetMapping("/alert/{alertId}") public List<MediaResponse> byAlert(@io.swagger.v3.oas.annotations.Parameter(hidden=true) Principal p, @io.swagger.v3.oas.annotations.Parameter(hidden=true) @RequestHeader(value="X-Account-Id", required=false) Long h, @PathVariable Long alertId) { return service.byAlert(accounts.resolve(p,h), alertId); }
    @Operation(operationId = "listMediaByEvent", summary = "Liệt kê media của mission event")
    @ApiResponses({@ApiResponse(responseCode="200", description="Danh sách metadata", content=@Content(mediaType="application/json", schema=@Schema(implementation=MediaResponse.class), examples=@ExampleObject(value="{\"data\":[]}"))), @ApiResponse(responseCode="404", description="Không tìm thấy hoặc không có quyền", content=@Content(mediaType="application/json", schema=@Schema(implementation=com.hsmibot.common.api.ApiError.class), examples=@ExampleObject(value="{\"code\":\"NOT_FOUND\",\"message\":\"Mission event not found\",\"fieldErrors\":{}}")))})
    @GetMapping("/event/{eventId}") public List<MediaResponse> byEvent(@io.swagger.v3.oas.annotations.Parameter(hidden=true) Principal p, @io.swagger.v3.oas.annotations.Parameter(hidden=true) @RequestHeader(value="X-Account-Id", required=false) Long h, @PathVariable Long eventId) { return service.byEvent(accounts.resolve(p,h), eventId); }
    @Operation(operationId = "createMediaMetadata", summary = "Tạo metadata media")
    @ApiResponses({@ApiResponse(responseCode="200", description="Metadata đã tạo", content=@Content(mediaType="application/json", schema=@Schema(implementation=MediaResponse.class), examples=@ExampleObject(value="{\"data\":{\"id\":1,\"mediaType\":\"IMAGE\"}}"))), @ApiResponse(responseCode="400", description="Dữ liệu không hợp lệ hoặc trùng reference", content=@Content(mediaType="application/json", schema=@Schema(implementation=com.hsmibot.common.api.ApiError.class), examples=@ExampleObject(value="{\"code\":\"INVALID_REQUEST\",\"message\":\"Exactly one alertId or missionEventId is required\",\"fieldErrors\":{}}"))), @ApiResponse(responseCode="404", description="Reference không tồn tại hoặc không có quyền", content=@Content(mediaType="application/json", schema=@Schema(implementation=com.hsmibot.common.api.ApiError.class), examples=@ExampleObject(value="{\"code\":\"NOT_FOUND\",\"message\":\"Alert not found\",\"fieldErrors\":{}}")))})
    @PostMapping public MediaResponse create(@io.swagger.v3.oas.annotations.Parameter(hidden=true) Principal p, @io.swagger.v3.oas.annotations.Parameter(hidden=true) @RequestHeader(value="X-Account-Id", required=false) Long h, @Valid @RequestBody MediaRequest request) { return service.create(accounts.resolve(p,h), request); }
    @Operation(operationId = "deleteMediaMetadata", summary = "Xóa metadata media")
    @ApiResponses({@ApiResponse(responseCode="204", description="Metadata đã xóa", content=@Content(mediaType="application/json", schema=@Schema(implementation=MediaResponse.class), examples=@ExampleObject(value="{\"data\":null}"))), @ApiResponse(responseCode="404", description="Không tìm thấy hoặc không có quyền", content=@Content(mediaType="application/json", schema=@Schema(implementation=com.hsmibot.common.api.ApiError.class), examples=@ExampleObject(value="{\"code\":\"NOT_FOUND\",\"message\":\"Media not found\",\"fieldErrors\":{}}")))})
    @DeleteMapping("/{id}") public void delete(@io.swagger.v3.oas.annotations.Parameter(hidden=true) Principal p, @io.swagger.v3.oas.annotations.Parameter(hidden=true) @RequestHeader(value="X-Account-Id", required=false) Long h, @PathVariable Long id) { service.delete(accounts.resolve(p,h), id); }
}
