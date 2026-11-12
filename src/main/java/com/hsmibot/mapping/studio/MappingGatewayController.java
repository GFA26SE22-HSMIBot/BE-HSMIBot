package com.hsmibot.mapping.studio;

import com.hsmibot.common.api.ApiError;
import com.hsmibot.workflow.service.GatewayCredentials;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.ExampleObject;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import java.io.IOException;
import static com.hsmibot.house.service.HouseAccess.error;

@RestController
@RequestMapping(value="/api/gateway/robots/{robotId}/mapping",produces="application/json")
@Tag(name="Mapping")
@SecurityRequirement(name="robotGatewayKey")
@ApiResponses({
    @ApiResponse(responseCode="204",description="Đã lưu trong bộ nhớ"),
    @ApiResponse(responseCode="400",description="MAPPING_PREVIEW_INVALID: Content-Type khác image/x-portable-graymap, thân > 4 MiB, không phải P5 8-bit, kích thước khác width/height hoặc ngoài 1..2048, tham số query sai; MAP_NAME_INVALID cho saved-maps",content=@Content(mediaType="application/json",schema=@Schema(implementation=ApiError.class),examples=@ExampleObject(value="{\"code\":\"MAPPING_PREVIEW_INVALID\",\"message\":\"Ảnh PGM hoặc tham số preview không hợp lệ.\",\"fieldErrors\":{}}"))),
    @ApiResponse(responseCode="401",description="GATEWAY_UNAUTHORIZED: key thiếu/sai hoặc Backend chưa cấu hình",content=@Content(mediaType="application/json",schema=@Schema(implementation=ApiError.class),examples=@ExampleObject(value="{\"code\":\"GATEWAY_UNAUTHORIZED\",\"message\":\"Robot Gateway credential không hợp lệ.\",\"fieldErrors\":{}}"))),
    @ApiResponse(responseCode="403",description="GATEWAY_ROBOT_MISMATCH: robotId không phải Robot MQTT đã cấu hình",content=@Content(mediaType="application/json",schema=@Schema(implementation=ApiError.class),examples=@ExampleObject(value="{\"code\":\"GATEWAY_ROBOT_MISMATCH\",\"message\":\"Robot không thuộc Gateway đã cấu hình.\",\"fieldErrors\":{}}"))),
    @ApiResponse(responseCode="404",description="ROBOT_NOT_FOUND",content=@Content(mediaType="application/json",schema=@Schema(implementation=ApiError.class),examples=@ExampleObject(value="{\"code\":\"ROBOT_NOT_FOUND\",\"message\":\"Không tìm thấy Robot.\",\"fieldErrors\":{}}"))),
    @ApiResponse(responseCode="409",description="MAPPING_PREVIEW_STALE: sequence không lớn hơn bản đã lưu (saved-maps: cùng name; gửi lại đúng bundle cũ trả 204)",content=@Content(mediaType="application/json",schema=@Schema(implementation=ApiError.class),examples=@ExampleObject(value="{\"code\":\"MAPPING_PREVIEW_STALE\",\"message\":\"sequence không mới hơn bản đã lưu.\",\"fieldErrors\":{}}")))
})
public class MappingGatewayController {
    public static final String PGM = "image/x-portable-graymap";
    private final MappingStudioService service;
    private final GatewayCredentials credentials;
    public MappingGatewayController(MappingStudioService service, GatewayCredentials credentials) { this.service = service; this.credentials = credentials; }

    @PostMapping("/preview")
    @Operation(operationId="uploadRobotMappingPreview",summary="Gateway gửi ảnh xem trước map đang quét",
        requestBody=@io.swagger.v3.oas.annotations.parameters.RequestBody(required=true,description="PGM P5 8-bit thô (0 occupied, 254 free, 205 unknown; hàng 0 = y lớn nhất), tối đa 4 MiB",
            content=@Content(mediaType=PGM,schema=@Schema(type="string",format="binary"))))
    public ResponseEntity<Void> preview(@Parameter(description="Robot database ID khớp Gateway",required=true,example="3") @PathVariable Long robotId,
        @Parameter(description="Key bắt buộc của Robot; thiếu trả 401",required=true) @RequestHeader(value="X-Robot-Gateway-Key",required=false) String key,
        @Parameter(description="Số nguyên > 0, tăng dần theo Robot",required=true,example="42") @RequestParam(required=false) String sequence,
        @Parameter(description="Mét/pixel, (0, 10]",required=true,example="0.05") @RequestParam(required=false) String resolution,
        @Parameter(description="Gốc X (mét), |x| <= 1000",required=true,example="-10.0") @RequestParam(required=false) String originX,
        @Parameter(description="Gốc Y (mét), |y| <= 1000",required=true,example="-10.0") @RequestParam(required=false) String originY,
        @Parameter(description="Pixel 1..2048, bằng header PGM",required=true,example="384") @RequestParam(required=false) String width,
        @Parameter(description="Pixel 1..2048, bằng header PGM",required=true,example="384") @RequestParam(required=false) String height,
        @Parameter(hidden=true) HttpServletRequest request) {
        credentials.validateKey(key);
        service.ingestPreview(robotId, new MappingStudioService.Upload(sequence, resolution, originX, originY, width, height), body(request));
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/saved-maps/{name}")
    @Operation(operationId="uploadRobotSavedMap",summary="Gateway tải lên bundle map đã lưu",
        requestBody=@io.swagger.v3.oas.annotations.parameters.RequestBody(required=true,description="Đúng PGM P5 8-bit đã ghi cho SAVE_MAP, tối đa 4 MiB; Backend giữ 3 bundle gần nhất mỗi Robot",
            content=@Content(mediaType=PGM,schema=@Schema(type="string",format="binary"))))
    public ResponseEntity<Void> saved(@Parameter(description="Robot database ID khớp Gateway",required=true,example="3") @PathVariable Long robotId,
        @Parameter(description="Tên map ^[a-z][a-z0-9_]{2,47}$",required=true,example="home_20261110") @PathVariable String name,
        @Parameter(description="Key bắt buộc của Robot; thiếu trả 401",required=true) @RequestHeader(value="X-Robot-Gateway-Key",required=false) String key,
        @Parameter(description="Số nguyên > 0",required=true,example="43") @RequestParam(required=false) String sequence,
        @Parameter(description="Mét/pixel, (0, 10]",required=true,example="0.05") @RequestParam(required=false) String resolution,
        @Parameter(description="Gốc X (mét)",required=true,example="-10.0") @RequestParam(required=false) String originX,
        @Parameter(description="Gốc Y (mét)",required=true,example="-10.0") @RequestParam(required=false) String originY,
        @Parameter(description="Pixel 1..2048",required=true,example="384") @RequestParam(required=false) String width,
        @Parameter(description="Pixel 1..2048",required=true,example="384") @RequestParam(required=false) String height,
        @Parameter(hidden=true) HttpServletRequest request) {
        credentials.validateKey(key);
        service.ingestSaved(robotId, name, new MappingStudioService.Upload(sequence, resolution, originX, originY, width, height), body(request));
        return ResponseEntity.noContent().build();
    }

    /** Raw body read only after authentication, with a hard cap whatever Content-Length claims. */
    private static byte[] body(HttpServletRequest request) {
        var type = request.getContentType();
        if (type == null || !type.toLowerCase(java.util.Locale.ROOT).startsWith(PGM) || request.getContentLengthLong() > MappingStudioService.BODY_LIMIT)
            throw invalid();
        try (var in = request.getInputStream()) {
            var bytes = in.readNBytes(MappingStudioService.BODY_LIMIT + 1);
            if (bytes.length > MappingStudioService.BODY_LIMIT) throw invalid();
            return bytes;
        } catch (IOException e) { throw invalid(); }
    }
    private static com.hsmibot.common.api.ApiException invalid() {
        return error(400, "MAPPING_PREVIEW_INVALID", "Ảnh PGM hoặc tham số preview không hợp lệ.");
    }
}
