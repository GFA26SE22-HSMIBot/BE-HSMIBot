package com.hsmibot.auth.controller;

import com.hsmibot.account.dto.AccountDto;
import com.hsmibot.auth.config.AuthProperties;
import com.hsmibot.auth.dto.AuthRequests;
import com.hsmibot.auth.service.AuthService;
import com.hsmibot.common.api.*;
import jakarta.servlet.http.*;
import jakarta.validation.Valid;
import org.springframework.http.*;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;
import java.util.Arrays;
import java.util.Map;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.Parameters;
import io.swagger.v3.oas.annotations.enums.ParameterIn;
import io.swagger.v3.oas.annotations.media.*;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.*;
import io.swagger.v3.oas.annotations.tags.Tag;
import com.hsmibot.common.config.ApiExamples;

@RestController
@Tag(name = "Authentication", description = "Đăng ký, đăng nhập, token và quản lý phiên cho Web/Mobile.")
@RequestMapping(value = "/api/auth", produces = "application/json")
public class AuthController {
    public static final String COOKIE = "hsmibot_refresh";
    private final AuthService service;
    private final AuthProperties properties;
    private final com.hsmibot.auth.service.EmailVerificationService verification;
    private final com.hsmibot.auth.service.RateLimitService limits;
    public AuthController(AuthService service, AuthProperties properties, com.hsmibot.auth.service.EmailVerificationService verification,
        com.hsmibot.auth.service.RateLimitService limits) {
        this.service = service; this.properties = properties; this.verification = verification; this.limits = limits;
    }

    @Operation(operationId = "registerAccount", summary = "Đăng ký tài khoản", description = "API công khai. Email được trim/lowercase và duy nhất; password hash BCrypt. Tạo Account PENDING_VERIFICATION, không tạo House/cấp token. Gửi OTP 6 số qua email sau khi commit; xác minh rồi quay về login. Nếu SMTP lỗi hoặc vượt giới hạn gửi, Account vẫn tồn tại: dùng endpoint gửi lại OTP, không đăng ký lại.",
        requestBody = @io.swagger.v3.oas.annotations.parameters.RequestBody(content = @Content(mediaType = "application/json", examples = {@ExampleObject(name = "web", value = "{\"email\":\"user@example.com\",\"password\":\"password123\",\"fullName\":\"Nguyễn An\",\"phone\":\"0901234567\"}")})))
    @SecurityRequirements
    @Parameters(@Parameter(name = "X-Client-Type", in = ParameterIn.HEADER,
        description = "web (mặc định): refresh qua cookie HttpOnly; mobile: refresh qua JSON, chỉ dành cho native/Postman không gửi Origin/Cookie. Header này không cấp quyền.",
        schema = @Schema(type = "string", allowableValues = {"web", "mobile"}, defaultValue = "web"), example = "web"))
    @ApiResponses({
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "201", description = "Tạo tài khoản chưa xác minh và gửi OTP", useReturnTypeSchema = true, content = @Content(mediaType = "application/json", examples = {@ExampleObject(name = "profile", value = ApiExamples.REGISTER_PROFILE)})),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "401", description = "Bearer gửi kèm không hợp lệ", content = @Content(mediaType = "application/json", schema = @Schema(implementation = ApiError.class), examples = @ExampleObject(value = ApiExamples.UNAUTHORIZED))),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "429", description = "Vượt giới hạn đăng ký 30/IP/giờ hoặc gửi OTP; nếu Account đã tạo thì vẫn được giữ", content = @Content(mediaType = "application/json", schema = @Schema(implementation = ApiError.class), examples = @ExampleObject(value = ApiExamples.OTP_RATE))),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "503", description = "Gửi email thất bại; Account đã tạo vẫn được giữ", content = @Content(mediaType = "application/json", schema = @Schema(implementation = ApiError.class), examples = @ExampleObject(value = ApiExamples.EMAIL_UNAVAILABLE))),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "400", description = "Dữ liệu hoặc loại client không hợp lệ", content = @Content(mediaType = "application/json", schema = @Schema(implementation = ApiError.class), examples = {@ExampleObject(name = "validation", value = ApiExamples.VALIDATION), @ExampleObject(name = "malformedJson", value = ApiExamples.INVALID_REQUEST), @ExampleObject(name = "client", value = ApiExamples.INVALID_CLIENT)})),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "403", description = "Origin không được phép", content = @Content(mediaType = "application/json", schema = @Schema(implementation = ApiError.class), examples = {@ExampleObject(name = "origin", value = ApiExamples.ORIGIN), @ExampleObject(name = "cors", value = ApiExamples.CORS_ORIGIN)})),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "409", description = "Email đã tồn tại hoặc xung đột dữ liệu", content = @Content(mediaType = "application/json", schema = @Schema(implementation = ApiError.class), examples = {@ExampleObject(name = "duplicateEmail", value = ApiExamples.DUPLICATE_EMAIL), @ExampleObject(name = "conflict", value = ApiExamples.CONFLICT)}))
    })
    @PostMapping("/register")
    public ResponseEntity<ApiResponse<AccountDto.Profile>> register(@Valid @RequestBody AuthRequests.Register request, HttpServletRequest http) {
        limits.consume("register-ip", http.getRemoteAddr(), 30, java.time.Duration.ofHours(1), "OTP_RATE_LIMITED");
        var profile = service.register(request);
        verification.request(request.email(), http.getRemoteAddr());
        return ResponseEntity.status(HttpStatus.CREATED).body(ApiResponse.of(profile));
    }

    @Operation(operationId = "loginAccount", summary = "Đăng nhập", description = "API công khai, email + password. Chỉ cấp token khi email đã xác minh; Account cũ cũng phải xác minh OTP. Account chỉ dùng Google chưa hỗ trợ login mật khẩu. Web nhận refresh token trong cookie hsmibot_refresh (HttpOnly, path /api/auth, Secure/SameSite theo cấu hình); JSON refreshToken=null. Mobile nhận refreshToken trong JSON và không được gửi Origin/Cookie. Access JWT sống 15 phút; mỗi login tạo một phiên độc lập với refresh token 7 ngày.",
        requestBody = @io.swagger.v3.oas.annotations.parameters.RequestBody(content = @Content(mediaType = "application/json", examples = {@ExampleObject(name = "web", value = "{\"email\":\"user@example.com\",\"password\":\"password123\"}")})))
    @SecurityRequirements
    @Parameters(@Parameter(name = "X-Client-Type", in = ParameterIn.HEADER,
        description = "web (mặc định): refresh qua cookie HttpOnly; mobile: refresh qua JSON, chỉ dành cho native/Postman không gửi Origin/Cookie. Header này không cấp quyền.",
        schema = @Schema(type = "string", allowableValues = {"web", "mobile"}, defaultValue = "web"), example = "web"))
    @ApiResponses({
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "200", description = "Đăng nhập thành công", useReturnTypeSchema = true, content = @Content(mediaType = "application/json", examples = {@ExampleObject(name = "web", value = ApiExamples.WEB_TOKENS), @ExampleObject(name = "mobile", value = ApiExamples.MOBILE_TOKENS)})),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "400", description = "Dữ liệu hoặc loại client không hợp lệ", content = @Content(mediaType = "application/json", schema = @Schema(implementation = ApiError.class), examples = {@ExampleObject(name = "validation", value = ApiExamples.VALIDATION), @ExampleObject(name = "malformedJson", value = ApiExamples.INVALID_REQUEST), @ExampleObject(name = "client", value = ApiExamples.INVALID_CLIENT)})),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "401", description = "Email/password không đúng hoặc Bearer gửi kèm không hợp lệ", content = @Content(mediaType = "application/json", schema = @Schema(implementation = ApiError.class), examples = {@ExampleObject(name = "credentials", value = ApiExamples.CREDENTIALS), @ExampleObject(name = "jwt", value = ApiExamples.UNAUTHORIZED)})),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "403", description = "Account chưa xác minh/bị vô hiệu hóa hoặc Origin bị từ chối", content = @Content(mediaType = "application/json", schema = @Schema(implementation = ApiError.class), examples = {@ExampleObject(name = "inactive", value = ApiExamples.INACTIVE), @ExampleObject(name = "emailNotVerified", value = ApiExamples.NOT_VERIFIED), @ExampleObject(name = "origin", value = ApiExamples.ORIGIN), @ExampleObject(name = "cors", value = ApiExamples.CORS_ORIGIN)}))
    })
    @PostMapping("/login")
    public ApiResponse<AuthService.Tokens> login(@Valid @RequestBody AuthRequests.Login request,
        HttpServletRequest http, HttpServletResponse response) {
        return deliver(service.login(request, client(http)), http, response);
    }

    @Operation(operationId = "refreshSession", summary = "Cấp JWT mới và xoay refresh token", description = "Không yêu cầu Bearer; xác thực bằng refresh token, Account phải ACTIVE và đã xác minh email. Web gửi cookie tự động, body {} hoặc không có body. Mobile gửi refreshToken trong JSON. Token mới giữ hạn 7 ngày tuyệt đối của phiên. Reuse token đã thu hồi sẽ thu hồi cả family, kể cả token mới; client phải tuần tự hóa refresh. Sau refresh cập nhật JWT trong Authorize.",
        requestBody = @io.swagger.v3.oas.annotations.parameters.RequestBody(content = @Content(mediaType = "application/json", examples = {@ExampleObject(name = "web", value = "{}"), @ExampleObject(name = "mobile", value = "{\"refreshToken\":\"<opaque-refresh-token>\"}")})))
    @SecurityRequirements
    @Parameters(@Parameter(name = "X-Client-Type", in = ParameterIn.HEADER,
        description = "web (mặc định): refresh qua cookie HttpOnly; mobile: refresh qua JSON, chỉ dành cho native/Postman không gửi Origin/Cookie. Header này không cấp quyền.",
        schema = @Schema(type = "string", allowableValues = {"web", "mobile"}, defaultValue = "web"), example = "web"))
    @ApiResponses({
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "200", description = "Token được thay mới", useReturnTypeSchema = true, content = @Content(mediaType = "application/json", examples = {@ExampleObject(name = "web", value = ApiExamples.WEB_TOKENS), @ExampleObject(name = "mobile", value = ApiExamples.MOBILE_TOKENS)})),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "400", description = "Dữ liệu/client hoặc cách truyền refresh token không hợp lệ", content = @Content(mediaType = "application/json", schema = @Schema(implementation = ApiError.class), examples = {@ExampleObject(name = "validation", value = ApiExamples.REFRESH_VALIDATION), @ExampleObject(name = "malformedJson", value = ApiExamples.INVALID_REQUEST), @ExampleObject(name = "client", value = ApiExamples.INVALID_CLIENT), @ExampleObject(name = "required", value = ApiExamples.REQUIRED_REFRESH), @ExampleObject(name = "cookieOnly", value = ApiExamples.COOKIE_REFRESH)})),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "401", description = "Refresh token hết hạn/không hợp lệ hoặc bị dùng lại", content = @Content(mediaType = "application/json", schema = @Schema(implementation = ApiError.class), examples = {@ExampleObject(name = "invalidRefresh", value = ApiExamples.INVALID_REFRESH), @ExampleObject(name = "reuse", value = ApiExamples.REUSE), @ExampleObject(name = "jwt", value = ApiExamples.UNAUTHORIZED)})),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "403", description = "Account chưa xác minh/bị vô hiệu hóa hoặc Origin bị từ chối", content = @Content(mediaType = "application/json", schema = @Schema(implementation = ApiError.class), examples = {@ExampleObject(name = "inactive", value = ApiExamples.INACTIVE), @ExampleObject(name = "emailNotVerified", value = ApiExamples.NOT_VERIFIED), @ExampleObject(name = "origin", value = ApiExamples.ORIGIN), @ExampleObject(name = "cors", value = ApiExamples.CORS_ORIGIN)}))
    })
    @PostMapping("/refresh")
    public ApiResponse<AuthService.Tokens> refresh(@Valid @RequestBody(required = false) AuthRequests.Refresh request,
        HttpServletRequest http, HttpServletResponse response) {
        try {
            return deliver(service.refresh(rawToken(request, http), client(http)), http, response);
        } catch (ApiException e) {
            if ("WEB".equals(client(http))) clearCookie(response);
            throw e;
        }
    }

    @Operation(operationId = "logoutSession", summary = "Đăng xuất phiên hiện tại", description = "Không yêu cầu Bearer; thu hồi family của refresh token. Web dùng cookie, body {} hoặc không có body; cookie sẽ được xóa. Mobile gửi refreshToken trong JSON. Lặp lại logout với token đã biết vẫn thành công. Access JWT cũ không bị blacklist và còn hiệu lực tối đa 15 phút.",
        requestBody = @io.swagger.v3.oas.annotations.parameters.RequestBody(content = @Content(mediaType = "application/json", examples = {@ExampleObject(name = "web", value = "{}"), @ExampleObject(name = "mobile", value = "{\"refreshToken\":\"<opaque-refresh-token>\"}")})))
    @SecurityRequirements
    @Parameters(@Parameter(name = "X-Client-Type", in = ParameterIn.HEADER,
        description = "web (mặc định): refresh qua cookie HttpOnly; mobile: refresh qua JSON, chỉ dành cho native/Postman không gửi Origin/Cookie. Header này không cấp quyền.",
        schema = @Schema(type = "string", allowableValues = {"web", "mobile"}, defaultValue = "web"), example = "web"))
    @ApiResponses({
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "200", description = "Đã thu hồi phiên", useReturnTypeSchema = true, content = @Content(mediaType = "application/json", examples = {@ExampleObject(name = "message", value = "{\"data\":{\"message\":\"Đã đăng xuất.\"}}")})),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "400", description = "Dữ liệu/client hoặc cách truyền refresh token không hợp lệ", content = @Content(mediaType = "application/json", schema = @Schema(implementation = ApiError.class), examples = {@ExampleObject(name = "validation", value = ApiExamples.REFRESH_VALIDATION), @ExampleObject(name = "malformedJson", value = ApiExamples.INVALID_REQUEST), @ExampleObject(name = "client", value = ApiExamples.INVALID_CLIENT), @ExampleObject(name = "required", value = ApiExamples.REQUIRED_REFRESH), @ExampleObject(name = "cookieOnly", value = ApiExamples.COOKIE_REFRESH)})),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "401", description = "Refresh token không được nhận diện hoặc Bearer gửi kèm không hợp lệ", content = @Content(mediaType = "application/json", schema = @Schema(implementation = ApiError.class), examples = {@ExampleObject(name = "refresh", value = ApiExamples.INVALID_REFRESH), @ExampleObject(name = "jwt", value = ApiExamples.UNAUTHORIZED)})),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "403", description = "Origin không được phép", content = @Content(mediaType = "application/json", schema = @Schema(implementation = ApiError.class), examples = {@ExampleObject(name = "origin", value = ApiExamples.ORIGIN), @ExampleObject(name = "cors", value = ApiExamples.CORS_ORIGIN)}))
    })
    @PostMapping("/logout")
    public ApiResponse<Map<String, String>> logout(@Valid @RequestBody(required = false) AuthRequests.Refresh request,
        HttpServletRequest http, HttpServletResponse response) {
        try {
            service.logout(rawToken(request, http), client(http));
        } finally {
            if ("WEB".equals(client(http))) clearCookie(response);
        }
        return ApiResponse.of(Map.of("message", "Đã đăng xuất."));
    }

    @Operation(operationId = "logoutAllSessions", summary = "Đăng xuất tất cả thiết bị", description = "Yêu cầu Bearer JWT của Account ACTIVE. Thu hồi mọi refresh token của account và xóa cookie web. Access JWT đã cấp vẫn có hiệu lực đến khi hết hạn, tối đa 15 phút.")
    @SecurityRequirement(name = "bearerAuth")
    @ApiResponses({
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "200", description = "Đã thu hồi mọi phiên", useReturnTypeSchema = true, content = @Content(mediaType = "application/json", examples = {@ExampleObject(name = "message", value = "{\"data\":{\"message\":\"Đã đăng xuất khỏi tất cả thiết bị.\"}}")})),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "401", description = "Thiếu JWT, JWT hết hạn/không hợp lệ hoặc account không tồn tại", content = @Content(mediaType = "application/json", schema = @Schema(implementation = ApiError.class), examples = {@ExampleObject(name = "jwt", value = ApiExamples.UNAUTHORIZED)})),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "403", description = "Account bị vô hiệu hóa hoặc Origin CORS không được phép", content = @Content(mediaType = "application/json", schema = @Schema(implementation = ApiError.class), examples = {@ExampleObject(name = "inactive", value = ApiExamples.INACTIVE), @ExampleObject(name = "emailNotVerified", value = ApiExamples.NOT_VERIFIED), @ExampleObject(name = "cors", value = ApiExamples.CORS_ORIGIN)}))
    })
    @PostMapping("/logout-all")
    public ApiResponse<Map<String, String>> logoutAll(@Parameter(hidden = true) @AuthenticationPrincipal Jwt jwt, HttpServletResponse response) {
        service.logoutAll(Long.valueOf(jwt.getSubject()));
        clearCookie(response);
        return ApiResponse.of(Map.of("message", "Đã đăng xuất khỏi tất cả thiết bị."));
    }

    public ApiResponse<AuthService.Tokens> deliver(AuthService.Tokens tokens,
        HttpServletRequest request, HttpServletResponse response) {
        response.setHeader("Cache-Control", "no-store");
        if ("MOBILE".equals(client(request))) return ApiResponse.of(tokens);
        response.addHeader(HttpHeaders.SET_COOKIE, cookie(tokens.refreshToken(), properties.refreshTtl().toSeconds()).toString());
        return ApiResponse.of(new AuthService.Tokens(tokens.accessToken(), tokens.tokenType(),
            tokens.expiresIn(), null, tokens.account()));
    }

    public void clearCookie(HttpServletResponse response) {
        response.addHeader(HttpHeaders.SET_COOKIE, cookie("", 0).toString());
    }
    private ResponseCookie cookie(String value, long maxAge) {
        return ResponseCookie.from(COOKIE, value).httpOnly(true).secure(properties.cookieSecure())
            .sameSite(properties.cookieSameSite()).path("/api/auth").maxAge(maxAge).build();
    }
    private String client(HttpServletRequest request) {
        return "mobile".equals(request.getHeader("X-Client-Type")) ? "MOBILE" : "WEB";
    }
    private String rawToken(AuthRequests.Refresh request, HttpServletRequest http) {
        if ("MOBILE".equals(client(http))) {
            if (request == null || request.refreshToken() == null || request.refreshToken().isBlank())
                throw new ApiException(HttpStatus.BAD_REQUEST, "REFRESH_TOKEN_REQUIRED", "Vui lòng cung cấp refresh token.");
            return request.refreshToken();
        }
        if (request != null && request.refreshToken() != null) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "COOKIE_REFRESH_REQUIRED", "Client web phải gửi refresh token qua cookie.");
        }
        return http.getCookies() == null ? null : Arrays.stream(http.getCookies())
            .filter(c -> COOKIE.equals(c.getName())).map(Cookie::getValue).findFirst().orElse(null);
    }
}
