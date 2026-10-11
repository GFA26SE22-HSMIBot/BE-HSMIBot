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
@Tag(name = "Authentication", description = "Google ID token đổi lấy phiên HSMIBot; không tự gộp email trùng.")
@RequestMapping(produces = "application/json")
public class GoogleAuthController {
    private final GoogleTokenVerifier verifier;
    private final GoogleAuthService google;
    private final AuthController auth;
    private final RateLimitService limits;
    public GoogleAuthController(GoogleTokenVerifier verifier, GoogleAuthService google,
        AuthController auth, RateLimitService limits) {
        this.verifier = verifier; this.google = google; this.auth = auth; this.limits = limits;
    }

    @Operation(operationId = "loginWithGoogle", summary = "Đăng nhập bằng Google",
        description = "Public. Client Google SDK gửi ID token JSON, không dùng redirect backend. Backend kiểm chứng RS256, issuer, allowed audience, expiry và email_verified=true từ token Google, không tin cờ do client gửi. Account mới ACTIVE, lưu emailVerifiedAt, không có mật khẩu, cấp phiên ngay và không gửi OTP HSMIBot. Account đã liên kết phải ACTIVE đã xác minh; không tự kích hoạt Account cũ. Email trùng Account chưa liên kết trả 409, không cấp token. JWT HSMIBot 15 phút/refresh 7 ngày: Web cookie HttpOnly, Mobile JSON. Tối đa 60 request/IP/giờ.")
    @SecurityRequirements
    @Parameters(@Parameter(name = "X-Client-Type", in = ParameterIn.HEADER,
        description = "web mặc định: Origin thuộc allowlist; mobile: native/Postman không gửi Origin/Cookie. Không cấp quyền.",
        schema = @Schema(type = "string", allowableValues = {"web", "mobile"}, defaultValue = "web"), example = "web"))
    @ApiResponses({
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "200", description = "Phiên HSMIBot đã cấp", content = @Content(mediaType = "application/json", schema = @Schema(implementation = IdentityRequests.TokenEnvelope.class), examples = @ExampleObject(value = ApiExamples.WEB_TOKENS))),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "400", description = "Dữ liệu/client/JSON không hợp lệ", content = @Content(mediaType = "application/json", schema = @Schema(implementation = ApiError.class), examples = {@ExampleObject(name = "case1", value = ApiExamples.VALIDATION), @ExampleObject(name = "case2", value = ApiExamples.INVALID_CLIENT), @ExampleObject(name = "case3", value = ApiExamples.INVALID_REQUEST)})),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "401", description = "Google ID token hoặc Bearer gửi kèm không hợp lệ", content = @Content(mediaType = "application/json", schema = @Schema(implementation = ApiError.class), examples = {@ExampleObject(name = "case1", value = ApiExamples.INVALID_GOOGLE), @ExampleObject(name = "case2", value = ApiExamples.UNAUTHORIZED)})),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "403", description = "Account chưa xác minh/bị vô hiệu hóa hoặc Origin sai", content = @Content(mediaType = "application/json", schema = @Schema(implementation = ApiError.class), examples = {@ExampleObject(name = "case1", value = ApiExamples.NOT_VERIFIED), @ExampleObject(name = "case2", value = ApiExamples.INACTIVE), @ExampleObject(name = "case3", value = ApiExamples.ORIGIN), @ExampleObject(name = "case4", value = ApiExamples.CORS_ORIGIN)})),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "409", description = "Cần xác thực Account cũ để liên kết hoặc race tạo Account", content = @Content(mediaType = "application/json", schema = @Schema(implementation = ApiError.class), examples = {@ExampleObject(name = "case1", value = ApiExamples.LINK_REQUIRED), @ExampleObject(name = "case2", value = ApiExamples.CONFLICT)})),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "429", description = "Vượt giới hạn login", content = @Content(mediaType = "application/json", schema = @Schema(implementation = ApiError.class), examples = @ExampleObject(value = ApiExamples.GOOGLE_RATE))),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "503", description = "Dịch vụ Google chưa sẵn sàng", content = @Content(mediaType = "application/json", schema = @Schema(implementation = ApiError.class), examples = @ExampleObject(value = ApiExamples.GOOGLE_UNAVAILABLE)))
    })
    @PostMapping("/api/auth/google")
    public ResponseEntity<ApiResponse<AuthService.Tokens>> login(@Valid @RequestBody IdentityRequests.GoogleLogin body,
        HttpServletRequest http, HttpServletResponse response) {
        limits.consume("google-login-ip", http.getRemoteAddr(), 60, Duration.ofHours(1), "GOOGLE_RATE_LIMITED");
        var identity = verifier.verify(body.idToken());
        String client = "mobile".equals(http.getHeader("X-Client-Type")) ? "MOBILE" : "WEB";
        var tokens = google.login(identity, client);
        response.setHeader("Cache-Control", "no-store");
        return ResponseEntity.ok(auth.deliver(tokens, http, response));
    }

    @Operation(operationId = "linkGoogleIdentity", summary = "Liên kết Google với tài khoản hiện tại", tags = "Accounts",
        description = "JWT HSMIBot xác định Account ACTIVE đã xác minh. Yêu cầu nhập lại mật khẩu và Google ID token mới; email phải trùng. Mỗi Account chỉ một Google identity; sub không thuộc Account khác. Liên kết cùng identity có tính idempotent. Không thay profile, không tạo phiên/House/role. Tối đa 5 lần/Account/15 phút và 30/IP/giờ. Account không có mật khẩu chưa hỗ trợ thao tác này.")
    @SecurityRequirement(name = "bearerAuth")
    @Parameters(@Parameter(name = "X-Client-Type", in = ParameterIn.HEADER,
        description = "web mặc định: Origin thuộc allowlist; mobile: native/Postman không gửi Origin/Cookie. Không cấp quyền.",
        schema = @Schema(type = "string", allowableValues = {"web", "mobile"}, defaultValue = "web"), example = "web"))
    @ApiResponses({
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "200", description = "Google đã liên kết", useReturnTypeSchema = true, content = @Content(mediaType = "application/json", examples = @ExampleObject(value = ApiExamples.GOOGLE_LINKED))),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "400", description = "Dữ liệu sai hoặc Account chưa có mật khẩu", content = @Content(mediaType = "application/json", schema = @Schema(implementation = ApiError.class), examples = {@ExampleObject(name = "case1", value = ApiExamples.VALIDATION), @ExampleObject(name = "case2", value = ApiExamples.INVALID_REQUEST), @ExampleObject(name = "case3", value = ApiExamples.INVALID_CLIENT), @ExampleObject(name = "case4", value = ApiExamples.NO_PASSWORD)})),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "401", description = "JWT/Google token/mật khẩu không hợp lệ", content = @Content(mediaType = "application/json", schema = @Schema(implementation = ApiError.class), examples = {@ExampleObject(name = "case1", value = ApiExamples.UNAUTHORIZED), @ExampleObject(name = "case2", value = ApiExamples.INVALID_GOOGLE), @ExampleObject(name = "case3", value = ApiExamples.CREDENTIALS)})),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "403", description = "Account chưa xác minh/bị vô hiệu hóa hoặc Origin sai", content = @Content(mediaType = "application/json", schema = @Schema(implementation = ApiError.class), examples = {@ExampleObject(name = "case1", value = ApiExamples.NOT_VERIFIED), @ExampleObject(name = "case2", value = ApiExamples.INACTIVE), @ExampleObject(name = "case3", value = ApiExamples.ORIGIN), @ExampleObject(name = "case4", value = ApiExamples.CORS_ORIGIN)})),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "409", description = "Email khác hoặc danh tính đã có liên kết khác", content = @Content(mediaType = "application/json", schema = @Schema(implementation = ApiError.class), examples = {@ExampleObject(name = "case1", value = ApiExamples.GOOGLE_MISMATCH), @ExampleObject(name = "case2", value = ApiExamples.ALREADY_LINKED), @ExampleObject(name = "case3", value = ApiExamples.CONFLICT)})),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "429", description = "Vượt giới hạn xác thực lại", content = @Content(mediaType = "application/json", schema = @Schema(implementation = ApiError.class), examples = {@ExampleObject(name = "case1", value = ApiExamples.REAUTH_RATE)})),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "503", description = "Dịch vụ Google chưa sẵn sàng", content = @Content(mediaType = "application/json", schema = @Schema(implementation = ApiError.class), examples = {@ExampleObject(name = "case1", value = ApiExamples.GOOGLE_UNAVAILABLE)}))
    })
    @PostMapping("/api/accounts/me/identities/google")
    public ApiResponse<IdentityRequests.Message> link(@Parameter(hidden = true) @AuthenticationPrincipal Jwt jwt,
        @Valid @RequestBody IdentityRequests.LinkGoogle body, HttpServletRequest http) {
        limits.consume("google-link-ip", http.getRemoteAddr(), 30, Duration.ofHours(1), "REAUTH_RATE_LIMITED");
        limits.consume("google-link-account", jwt.getSubject(), 5, Duration.ofMinutes(15), "REAUTH_RATE_LIMITED");
        google.link(Long.valueOf(jwt.getSubject()), verifier.verify(body.idToken()), body.currentPassword());
        return ApiResponse.of(new IdentityRequests.Message("Đã liên kết Google."));
    }
}

