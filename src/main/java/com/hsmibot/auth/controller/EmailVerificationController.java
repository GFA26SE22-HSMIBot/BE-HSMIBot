package com.hsmibot.auth.controller;

import com.hsmibot.auth.dto.IdentityRequests;
import com.hsmibot.auth.service.*;
import com.hsmibot.common.api.*;
import com.hsmibot.common.config.ApiExamples;
import jakarta.servlet.http.*;
import jakarta.validation.Valid;
import org.springframework.http.*;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.Parameters;
import io.swagger.v3.oas.annotations.enums.ParameterIn;
import io.swagger.v3.oas.annotations.media.*;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.*;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.time.Duration;

@RestController
@Tag(name = "Authentication", description = "OTP xác minh email trước khi đăng nhập.")
@RequestMapping(value = "/api/auth/email", produces = "application/json")
public class EmailVerificationController {
    private final EmailVerificationService verification;
    public EmailVerificationController(EmailVerificationService verification) { this.verification = verification; }

    @Operation(operationId = "requestEmailOtp", summary = "Gửi hoặc gửi lại OTP")
    @SecurityRequirements
    @Parameters(@Parameter(name = "X-Client-Type", in = ParameterIn.HEADER,
        description = "web mặc định: Origin thuộc allowlist; mobile: native/Postman không gửi Origin/Cookie. Không cấp quyền.",
        schema = @Schema(type = "string", allowableValues = {"web", "mobile"}, defaultValue = "web"), example = "web"))
    @ApiResponses({
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "202", description = "Yêu cầu đã được tiếp nhận", useReturnTypeSchema = true, content = @Content(mediaType = "application/json", examples = @ExampleObject(value = ApiExamples.OTP_REQUESTED))),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "400", description = "Dữ liệu/client/JSON không hợp lệ", content = @Content(mediaType = "application/json", schema = @Schema(implementation = ApiError.class), examples = {@ExampleObject(name = "case1", value = ApiExamples.VALIDATION), @ExampleObject(name = "case2", value = ApiExamples.INVALID_CLIENT), @ExampleObject(name = "case3", value = ApiExamples.INVALID_REQUEST)})),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "401", description = "Bearer gửi kèm không hợp lệ", content = @Content(mediaType = "application/json", schema = @Schema(implementation = ApiError.class), examples = {@ExampleObject(name = "case1", value = ApiExamples.UNAUTHORIZED)})),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "403", description = "Nguồn yêu cầu bị từ chối", content = @Content(mediaType = "application/json", schema = @Schema(implementation = ApiError.class), examples = {@ExampleObject(name = "case1", value = ApiExamples.ORIGIN), @ExampleObject(name = "case2", value = ApiExamples.CORS_ORIGIN)})),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "429", description = "Vượt giới hạn request", content = @Content(mediaType = "application/json", schema = @Schema(implementation = ApiError.class), examples = {@ExampleObject(name = "case1", value = ApiExamples.OTP_RATE)})),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "503", description = "SMTP hoặc OTP secret chưa sẵn sàng", content = @Content(mediaType = "application/json", schema = @Schema(implementation = ApiError.class), examples = {@ExampleObject(name = "case1", value = ApiExamples.EMAIL_UNAVAILABLE)}))
    })
    @PostMapping("/otp/request")
    public ResponseEntity<ApiResponse<IdentityRequests.Message>> request(@Valid @RequestBody IdentityRequests.OtpRequest body,
        HttpServletRequest http) {
        verification.request(body.email(), http.getRemoteAddr());
        return ResponseEntity.accepted().body(ApiResponse.of(new IdentityRequests.Message(
            "Nếu tài khoản đủ điều kiện, mã xác minh sẽ được gửi đến email.")));
    }

    @Operation(operationId = "verifyAccountEmail", summary = "Xác minh email bằng OTP")
    @SecurityRequirements
    @Parameters(@Parameter(name = "X-Client-Type", in = ParameterIn.HEADER,
        description = "web mặc định: Origin thuộc allowlist; mobile: native/Postman không gửi Origin/Cookie. Không cấp quyền.",
        schema = @Schema(type = "string", allowableValues = {"web", "mobile"}, defaultValue = "web"), example = "web"))
    @ApiResponses({
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "200", description = "Email đã xác minh", useReturnTypeSchema = true, content = @Content(mediaType = "application/json", examples = @ExampleObject(value = ApiExamples.OTP_VERIFIED))),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "400", description = "OTP sai/hết hạn/đã dùng hoặc request không hợp lệ", content = @Content(mediaType = "application/json", schema = @Schema(implementation = ApiError.class), examples = {@ExampleObject(name = "case1", value = ApiExamples.INVALID_OTP), @ExampleObject(name = "case2", value = ApiExamples.VALIDATION), @ExampleObject(name = "case3", value = ApiExamples.INVALID_REQUEST), @ExampleObject(name = "case4", value = ApiExamples.INVALID_CLIENT)})),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "401", description = "Bearer gửi kèm không hợp lệ", content = @Content(mediaType = "application/json", schema = @Schema(implementation = ApiError.class), examples = {@ExampleObject(name = "case1", value = ApiExamples.UNAUTHORIZED)})),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "403", description = "Nguồn yêu cầu bị từ chối", content = @Content(mediaType = "application/json", schema = @Schema(implementation = ApiError.class), examples = {@ExampleObject(name = "case1", value = ApiExamples.ORIGIN), @ExampleObject(name = "case2", value = ApiExamples.CORS_ORIGIN)})),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "429", description = "Vượt giới hạn request", content = @Content(mediaType = "application/json", schema = @Schema(implementation = ApiError.class), examples = {@ExampleObject(name = "case1", value = ApiExamples.OTP_RATE)})),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "503", description = "Chưa cấu hình OTP secret", content = @Content(mediaType = "application/json", schema = @Schema(implementation = ApiError.class), examples = {@ExampleObject(name = "case1", value = ApiExamples.EMAIL_UNAVAILABLE)}))
    })
    @PostMapping("/verify")
    public ApiResponse<IdentityRequests.Message> verify(@Valid @RequestBody IdentityRequests.VerifyEmail body, HttpServletRequest http) {
        verification.verify(body.email(), body.otp(), http.getRemoteAddr());
        return ApiResponse.of(new IdentityRequests.Message("Xác minh email thành công. Vui lòng đăng nhập."));
    }
    @Operation(operationId = "requestPasswordReset", summary = "Yêu cầu mã đặt lại mật khẩu qua email")
    @SecurityRequirements
    @Parameters(@Parameter(name = "X-Client-Type", in = ParameterIn.HEADER,
        description = "web mặc định: Origin thuộc allowlist; mobile: native/Postman không gửi Origin/Cookie. Không cấp quyền.",
        schema = @Schema(type = "string", allowableValues = {"web", "mobile"}, defaultValue = "web"), example = "web"))
    @ApiResponses({
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "202", description = "Yêu cầu đã được tiếp nhận", useReturnTypeSchema = true, content = @Content(mediaType = "application/json", examples = @ExampleObject(value = ApiExamples.OTP_REQUESTED))),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "400", description = "Dữ liệu/client/JSON không hợp lệ", content = @Content(mediaType = "application/json", schema = @Schema(implementation = ApiError.class), examples = {@ExampleObject(name = "case1", value = ApiExamples.VALIDATION), @ExampleObject(name = "case2", value = ApiExamples.INVALID_CLIENT), @ExampleObject(name = "case3", value = ApiExamples.INVALID_REQUEST)})),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "401", description = "Bearer gửi kèm không hợp lệ", content = @Content(mediaType = "application/json", schema = @Schema(implementation = ApiError.class), examples = {@ExampleObject(name = "case1", value = ApiExamples.UNAUTHORIZED)})),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "403", description = "Nguồn yêu cầu bị từ chối", content = @Content(mediaType = "application/json", schema = @Schema(implementation = ApiError.class), examples = {@ExampleObject(name = "case1", value = ApiExamples.ORIGIN), @ExampleObject(name = "case2", value = ApiExamples.CORS_ORIGIN)})),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "429", description = "Vượt giới hạn request", content = @Content(mediaType = "application/json", schema = @Schema(implementation = ApiError.class), examples = {@ExampleObject(name = "case1", value = ApiExamples.OTP_RATE)})),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "503", description = "SMTP hoặc OTP secret chưa sẵn sàng", content = @Content(mediaType = "application/json", schema = @Schema(implementation = ApiError.class), examples = {@ExampleObject(name = "case1", value = ApiExamples.EMAIL_UNAVAILABLE)}))
    })
    @PostMapping("/password/request")
    public ResponseEntity<ApiResponse<IdentityRequests.Message>> requestPassword(@Valid @RequestBody IdentityRequests.OtpRequest body,
        HttpServletRequest http) {
        verification.requestReset(body.email(), http.getRemoteAddr());
        return ResponseEntity.accepted().body(ApiResponse.of(new IdentityRequests.Message(
            "Nếu tài khoản đủ điều kiện, mã đặt lại mật khẩu sẽ được gửi đến email.")));
    }

    @Operation(operationId = "resetAccountPassword", summary = "Đặt lại mật khẩu với mã xác nhận qua email")
    @SecurityRequirements
    @Parameters(@Parameter(name = "X-Client-Type", in = ParameterIn.HEADER,
        description = "web mặc định: Origin thuộc allowlist; mobile: native/Postman không gửi Origin/Cookie. Không cấp quyền.",
        schema = @Schema(type = "string", allowableValues = {"web", "mobile"}, defaultValue = "web"), example = "web"))
    @ApiResponses({
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "200", description = "Đã đổi mật khẩu và thu hồi các phiên làm mới. Mã truy cập hiện tại hết hiệu lực theo thời hạn.", useReturnTypeSchema = true, content = @Content(mediaType = "application/json", examples = @ExampleObject(value = "{\"data\":{\"message\":\"Đã đổi mật khẩu. Vui lòng đăng nhập lại.\"}}"))),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "400", description = "OTP sai/hết hạn/đã dùng hoặc request không hợp lệ", content = @Content(mediaType = "application/json", schema = @Schema(implementation = ApiError.class), examples = {@ExampleObject(name = "case1", value = ApiExamples.INVALID_OTP), @ExampleObject(name = "case2", value = ApiExamples.VALIDATION), @ExampleObject(name = "case3", value = ApiExamples.INVALID_REQUEST), @ExampleObject(name = "case4", value = ApiExamples.INVALID_CLIENT)})),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "401", description = "Bearer gửi kèm không hợp lệ", content = @Content(mediaType = "application/json", schema = @Schema(implementation = ApiError.class), examples = {@ExampleObject(name = "case1", value = ApiExamples.UNAUTHORIZED)})),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "403", description = "Nguồn yêu cầu bị từ chối", content = @Content(mediaType = "application/json", schema = @Schema(implementation = ApiError.class), examples = {@ExampleObject(name = "case1", value = ApiExamples.ORIGIN), @ExampleObject(name = "case2", value = ApiExamples.CORS_ORIGIN)})),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "429", description = "Vượt giới hạn request", content = @Content(mediaType = "application/json", schema = @Schema(implementation = ApiError.class), examples = {@ExampleObject(name = "case1", value = ApiExamples.OTP_RATE)})),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "503", description = "Chưa cấu hình OTP secret", content = @Content(mediaType = "application/json", schema = @Schema(implementation = ApiError.class), examples = {@ExampleObject(name = "case1", value = ApiExamples.EMAIL_UNAVAILABLE)}))
    })
    @PostMapping("/password/reset")
    public ApiResponse<IdentityRequests.Message> resetPassword(@Valid @RequestBody IdentityRequests.ResetPassword body, HttpServletRequest http) {
        verification.resetPassword(body.email(), body.otp(), http.getRemoteAddr(), body.newPassword());
        return ApiResponse.of(new IdentityRequests.Message("Đã đổi mật khẩu. Vui lòng đăng nhập lại."));
    }
}
