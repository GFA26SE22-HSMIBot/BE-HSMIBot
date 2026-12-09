package com.hsmibot.account.controller;

import com.hsmibot.account.dto.AccountDto;
import com.hsmibot.auth.controller.AuthController;
import com.hsmibot.auth.dto.AuthRequests;
import com.hsmibot.auth.service.AuthService;
import com.hsmibot.common.api.ApiResponse;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import org.springframework.http.MediaType;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
import java.util.Map;
import com.hsmibot.common.api.ApiError;
import com.hsmibot.common.config.ApiExamples;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.*;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;

@RestController
@Tag(name = "Accounts", description = "Profile và mật khẩu của chính account đang đăng nhập; Account không lưu role.")
@SecurityRequirement(name = "bearerAuth")
@RequestMapping(value = "/api/accounts/me", produces = "application/json")
public class AccountController {
    private final AuthService service;
    private final AuthController auth;
    public AccountController(AuthService service, AuthController auth) { this.service = service; this.auth = auth; }

    @Operation(operationId = "getCurrentAccount", summary = "Lấy thông tin tài khoản hiện tại")
    @ApiResponses({
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "200", description = "Thông tin account", useReturnTypeSchema = true,
            content = @Content(mediaType = "application/json", examples = @ExampleObject(value = ApiExamples.PROFILE))),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "401", description = "JWT thiếu/hết hạn/không hợp lệ hoặc account không tồn tại",
            content = @Content(mediaType = "application/json", schema = @Schema(implementation = ApiError.class), examples = @ExampleObject(value = ApiExamples.UNAUTHORIZED))),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "403", description = "Account chưa xác minh/bị vô hiệu hóa hoặc Origin bị từ chối",
            content = @Content(mediaType = "application/json", schema = @Schema(implementation = ApiError.class), examples = {
                @ExampleObject(name = "inactive", value = ApiExamples.INACTIVE), @ExampleObject(name = "emailNotVerified", value = ApiExamples.NOT_VERIFIED), @ExampleObject(name = "cors", value = ApiExamples.CORS_ORIGIN)}))
    })
    @GetMapping
    public ApiResponse<AccountDto.Profile> me(@Parameter(hidden = true) @AuthenticationPrincipal Jwt jwt) {
        return ApiResponse.of(service.me(Long.valueOf(jwt.getSubject())));
    }
    @Operation(operationId = "updateCurrentAccount", summary = "Cập nhật profile",
        requestBody = @io.swagger.v3.oas.annotations.parameters.RequestBody(content = @Content(mediaType = "application/json",
            examples = @ExampleObject(name = "web", value = "{\"fullName\":\"Nguyễn An\",\"phone\":\"0901234567\",\"avatarUrl\":\"https://example.com/avatar.png\"}"))))
    @ApiResponses({
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "200", description = "Profile đã cập nhật", useReturnTypeSchema = true,
            content = @Content(mediaType = "application/json", examples = @ExampleObject(value = ApiExamples.PROFILE))),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "400", description = "Dữ liệu không hợp lệ",
            content = @Content(mediaType = "application/json", schema = @Schema(implementation = ApiError.class), examples = {
                @ExampleObject(name = "validation", value = ApiExamples.PROFILE_VALIDATION), @ExampleObject(name = "malformedJson", value = ApiExamples.INVALID_REQUEST)})),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "401", description = "JWT thiếu/hết hạn/không hợp lệ hoặc account không tồn tại",
            content = @Content(mediaType = "application/json", schema = @Schema(implementation = ApiError.class), examples = @ExampleObject(value = ApiExamples.UNAUTHORIZED))),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "403", description = "Account chưa xác minh/bị vô hiệu hóa hoặc Origin bị từ chối",
            content = @Content(mediaType = "application/json", schema = @Schema(implementation = ApiError.class), examples = {
                @ExampleObject(name = "inactive", value = ApiExamples.INACTIVE), @ExampleObject(name = "emailNotVerified", value = ApiExamples.NOT_VERIFIED), @ExampleObject(name = "cors", value = ApiExamples.CORS_ORIGIN)})),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "409", description = "Xung đột ràng buộc dữ liệu",
            content = @Content(mediaType = "application/json", schema = @Schema(implementation = ApiError.class), examples = @ExampleObject(value = ApiExamples.CONFLICT)))
    })
    @PutMapping
    public ApiResponse<AccountDto.Profile> update(@Parameter(hidden = true) @AuthenticationPrincipal Jwt jwt,
        @Valid @RequestBody AccountDto.Update request) {
        return ApiResponse.of(service.update(Long.valueOf(jwt.getSubject()), request));
    }

    @Operation(operationId = "uploadCurrentAccountAvatar", summary = "Tải ảnh đại diện từ thiết bị")
    @ApiResponses({
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "200", description = "Đã cập nhật ảnh đại diện", useReturnTypeSchema = true,
            content = @Content(mediaType = "application/json", examples = @ExampleObject(value = ApiExamples.PROFILE))),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "400", description = "Ảnh không hợp lệ",
            content = @Content(mediaType = "application/json", schema = @Schema(implementation = ApiError.class), examples = @ExampleObject(value = ApiExamples.INVALID_REQUEST))),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "401", description = "JWT thiếu/hết hạn/không hợp lệ hoặc account không tồn tại",
            content = @Content(mediaType = "application/json", schema = @Schema(implementation = ApiError.class), examples = @ExampleObject(value = ApiExamples.UNAUTHORIZED))),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "403", description = "Account chưa xác minh/bị vô hiệu hóa hoặc Origin bị từ chối",
            content = @Content(mediaType = "application/json", schema = @Schema(implementation = ApiError.class), examples = {
                @ExampleObject(name = "inactive", value = ApiExamples.INACTIVE), @ExampleObject(name = "emailNotVerified", value = ApiExamples.NOT_VERIFIED), @ExampleObject(name = "cors", value = ApiExamples.CORS_ORIGIN)})),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "413", description = "Ảnh vượt quá 5 MB",
            content = @Content(mediaType = "application/json", schema = @Schema(implementation = ApiError.class),
                examples = @ExampleObject(value = "{\"code\":\"FILE_TOO_LARGE\",\"message\":\"Ảnh đại diện tối đa 5 MB.\",\"fieldErrors\":{}}"))),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "415", description = "Chỉ hỗ trợ ảnh JPG hoặc PNG",
            content = @Content(mediaType = "application/json", schema = @Schema(implementation = ApiError.class),
                examples = @ExampleObject(value = "{\"code\":\"UNSUPPORTED_IMAGE_TYPE\",\"message\":\"Chỉ hỗ trợ ảnh JPG hoặc PNG.\",\"fieldErrors\":{}}")))
    })
    @PostMapping(value = "/avatar", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ApiResponse<AccountDto.Profile> uploadAvatar(@Parameter(hidden = true) @AuthenticationPrincipal Jwt jwt,
        @RequestPart("file") MultipartFile file) {
        return ApiResponse.of(service.updateAvatar(Long.valueOf(jwt.getSubject()), file));
    }

    @Operation(operationId = "uploadCurrentAccountAvatarBase64", summary = "Tải ảnh đại diện dạng JSON Base64 từ thiết bị")
    @ApiResponses({
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "200", description = "Đã cập nhật ảnh đại diện", useReturnTypeSchema = true,
            content = @Content(mediaType = "application/json", examples = @ExampleObject(value = ApiExamples.PROFILE))),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "400", description = "Ảnh không hợp lệ",
            content = @Content(mediaType = "application/json", schema = @Schema(implementation = ApiError.class), examples = @ExampleObject(value = ApiExamples.INVALID_REQUEST))),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "401", description = "JWT thiếu/hết hạn/không hợp lệ hoặc account không tồn tại",
            content = @Content(mediaType = "application/json", schema = @Schema(implementation = ApiError.class), examples = @ExampleObject(value = ApiExamples.UNAUTHORIZED))),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "403", description = "Account chưa xác minh/bị vô hiệu hóa hoặc Origin bị từ chối",
            content = @Content(mediaType = "application/json", schema = @Schema(implementation = ApiError.class), examples = {
                @ExampleObject(name = "inactive", value = ApiExamples.INACTIVE), @ExampleObject(name = "emailNotVerified", value = ApiExamples.NOT_VERIFIED), @ExampleObject(name = "cors", value = ApiExamples.CORS_ORIGIN)})),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "413", description = "Ảnh vượt quá 5 MB",
            content = @Content(mediaType = "application/json", schema = @Schema(implementation = ApiError.class),
                examples = @ExampleObject(value = "{\"code\":\"FILE_TOO_LARGE\",\"message\":\"Ảnh đại diện tối đa 5 MB.\",\"fieldErrors\":{}}"))),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "415", description = "Chỉ hỗ trợ ảnh JPG hoặc PNG",
            content = @Content(mediaType = "application/json", schema = @Schema(implementation = ApiError.class),
                examples = @ExampleObject(value = "{\"code\":\"UNSUPPORTED_IMAGE_TYPE\",\"message\":\"Chỉ hỗ trợ ảnh JPG hoặc PNG.\",\"fieldErrors\":{}}")))
    })
    @PostMapping(value = "/avatar", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ApiResponse<AccountDto.Profile> uploadAvatarBase64(@Parameter(hidden = true) @AuthenticationPrincipal Jwt jwt,
        @Valid @RequestBody AccountDto.AvatarBase64Request request) {
        return ApiResponse.of(service.updateAvatarBase64(Long.valueOf(jwt.getSubject()), request.dataUrl()));
    }
    @Operation(operationId = "changeCurrentPassword", summary = "Đổi mật khẩu",
        requestBody = @io.swagger.v3.oas.annotations.parameters.RequestBody(content = @Content(mediaType = "application/json",
            examples = @ExampleObject(name = "web", value = "{\"currentPassword\":\"password123\",\"newPassword\":\"newpassword123\"}"))))
    @ApiResponses({
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "200", description = "Đã đổi mật khẩu", useReturnTypeSchema = true,
            content = @Content(mediaType = "application/json", examples = @ExampleObject(value = "{\"data\":{\"message\":\"Đã đổi mật khẩu. Vui lòng đăng nhập lại.\"}}"))),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "400", description = "Dữ liệu không hợp lệ hoặc mật khẩu hiện tại sai",
            content = @Content(mediaType = "application/json", schema = @Schema(implementation = ApiError.class), examples = {
                @ExampleObject(name = "validation", value = ApiExamples.PASSWORD_VALIDATION), @ExampleObject(name = "currentPassword", value = ApiExamples.CURRENT_PASSWORD), @ExampleObject(name = "noPassword", value = ApiExamples.NO_PASSWORD),
                @ExampleObject(name = "malformedJson", value = ApiExamples.INVALID_REQUEST)})),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "401", description = "JWT thiếu/hết hạn/không hợp lệ hoặc account không tồn tại",
            content = @Content(mediaType = "application/json", schema = @Schema(implementation = ApiError.class), examples = @ExampleObject(value = ApiExamples.UNAUTHORIZED))),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "403", description = "ADMIN_CREDENTIALS_FIXED; Account bị vô hiệu hóa hoặc Origin bị từ chối",
            content = @Content(mediaType = "application/json", schema = @Schema(implementation = ApiError.class), examples = {
                @ExampleObject(name = "inactive", value = ApiExamples.INACTIVE), @ExampleObject(name = "emailNotVerified", value = ApiExamples.NOT_VERIFIED), @ExampleObject(name = "cors", value = ApiExamples.CORS_ORIGIN)}))
    })
    @PutMapping("/password")
    public ApiResponse<Map<String, String>> password(@Parameter(hidden = true) @AuthenticationPrincipal Jwt jwt,
        @Valid @RequestBody AuthRequests.ChangePassword request, HttpServletResponse response) {
        service.changePassword(Long.valueOf(jwt.getSubject()), request);
        auth.clearCookie(response);
        return ApiResponse.of(Map.of("message", "Đã đổi mật khẩu. Vui lòng đăng nhập lại."));
    }
}
