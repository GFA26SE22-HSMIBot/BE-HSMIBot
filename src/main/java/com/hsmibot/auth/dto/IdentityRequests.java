package com.hsmibot.auth.dto;

import com.hsmibot.auth.service.AuthService;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.*;
import java.util.Locale;

public final class IdentityRequests {
    private IdentityRequests() {}
    private static String normalize(String email) { return email == null ? null : email.strip().toLowerCase(Locale.ROOT); }

    @Schema(name = "EmailOtpRequest", description = "Yêu cầu gửi OTP, không tiết lộ tài khoản có tồn tại hay đã xác minh.")
    public record OtpRequest(
        @Schema(description = "Email được trim/lowercase.", format = "email", example = "user@example.com", requiredMode = Schema.RequiredMode.REQUIRED)
        @NotBlank(message = "Email không được để trống.") @Email(message = "Email không hợp lệ.")
        @Size(max = 255, message = "Email không vượt quá 255 ký tự.") String email) {
        public OtpRequest { email = normalize(email); }
    }
    @Schema(name = "VerifyEmailRequest", description = "OTP chỉ dùng một lần; thành công không cấp phiên đăng nhập.")
    public record VerifyEmail(
        @Schema(description = "Email cần xác minh.", format = "email", example = "user@example.com", requiredMode = Schema.RequiredMode.REQUIRED)
        @NotBlank(message = "Email không được để trống.") @Email(message = "Email không hợp lệ.")
        @Size(max = 255, message = "Email không vượt quá 255 ký tự.") String email,
        @Schema(description = "Chuỗi 6 chữ số, giữ số 0 đầu; không phải số nguyên.", example = "012345", pattern = "^[0-9]{6}$", minLength = 6, maxLength = 6, accessMode = Schema.AccessMode.WRITE_ONLY, requiredMode = Schema.RequiredMode.REQUIRED)
        @NotBlank(message = "Mã OTP không được để trống.") @Pattern(regexp = "[0-9]{6}", message = "Mã OTP phải gồm 6 chữ số.") String otp) {
        public VerifyEmail { email = normalize(email); }
    }
    @Schema(name = "GoogleLoginRequest", description = "ID token lấy từ Google SDK; không gửi access token HSMIBot vào đây.")
    public record GoogleLogin(
        @Schema(description = "Google ID token cần xác minh chữ ký, issuer, audience và expiry.", example = "<google-id-token>", accessMode = Schema.AccessMode.WRITE_ONLY, requiredMode = Schema.RequiredMode.REQUIRED)
        @NotBlank(message = "Google ID token không được để trống.") @Size(max = 16384, message = "Google ID token quá dài.") String idToken) {}
    @Schema(name = "LinkGoogleRequest", description = "JWT xác định Account; yêu cầu mật khẩu hiện tại và Google ID token mới. Không tự gộp email trùng.")
    public record LinkGoogle(
        @Schema(description = "Google ID token.", example = "<google-id-token>", accessMode = Schema.AccessMode.WRITE_ONLY, requiredMode = Schema.RequiredMode.REQUIRED)
        @NotBlank(message = "Google ID token không được để trống.") @Size(max = 16384, message = "Google ID token quá dài.") String idToken,
        @Schema(description = "Mật khẩu hiện tại; tối đa 72 byte UTF-8.", format = "password", example = "password123", accessMode = Schema.AccessMode.WRITE_ONLY, requiredMode = Schema.RequiredMode.REQUIRED)
        @NotBlank(message = "Mật khẩu hiện tại không được để trống.") @Size(max = 72, message = "Mật khẩu hiện tại quá dài.") String currentPassword) {}
    @Schema(name = "AuthMessage", description = "Thông báo kết quả, không chứa token.")
    public record Message(@Schema(description = "Thông báo tiếng Việt.", example = "Vui lòng đăng nhập.", requiredMode = Schema.RequiredMode.REQUIRED) String message) {}
    @Schema(name = "GoogleTokenResponse")
    public record TokenEnvelope(@Schema(description = "Phiên HSMIBot; Web refreshToken=null.", requiredMode = Schema.RequiredMode.REQUIRED) AuthService.Tokens data) {}

    @Schema(description = "Mã xác nhận đặt lại mật khẩu dùng một lần và mật khẩu mới")
    public record ResetPassword(
        @Schema(description="Địa chỉ nhận mã", example="user@example.com", format="email", requiredMode=Schema.RequiredMode.REQUIRED)
        @NotBlank @Email @Size(max=255) String email,
        @Schema(description="Mã sáu chữ số", example="012345", accessMode=Schema.AccessMode.WRITE_ONLY, requiredMode=Schema.RequiredMode.REQUIRED)
        @NotBlank @Pattern(regexp="[0-9]{6}") String otp,
        @Schema(description="Ít nhất 8 ký tự, tối đa 72 byte UTF-8", format="password", accessMode=Schema.AccessMode.WRITE_ONLY, requiredMode=Schema.RequiredMode.REQUIRED)
        @com.hsmibot.auth.validation.ValidPassword String newPassword) {
        public ResetPassword { email = normalize(email); }
    }
}
