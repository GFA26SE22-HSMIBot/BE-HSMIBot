package com.hsmibot.auth.dto;

import com.hsmibot.auth.validation.ValidPassword;
import jakarta.validation.constraints.*;
import java.util.Locale;
import io.swagger.v3.oas.annotations.media.Schema;

public final class AuthRequests {
    private AuthRequests() {}
    private static String normalize(String email) {
        return email == null ? null : email.strip().toLowerCase(Locale.ROOT);
    }
    @Schema(name = "RegisterRequest", description = "Đăng ký Account độc lập; không tạo House hoặc role.")
    public record Register(
        @Schema(description = "Email duy nhất, trim và chuyển chữ thường.", example = "user@example.com", format = "email", requiredMode = Schema.RequiredMode.REQUIRED)
        @NotBlank(message = "Email không được để trống.") @Email(message = "Email không hợp lệ.")
        @Size(max = 255, message = "Email không vượt quá 255 ký tự.") String email,
        @Schema(description = "Ít nhất 8 ký tự Unicode, tối đa 72 byte UTF-8. Không trim.", example = "password123", format = "password", accessMode = Schema.AccessMode.WRITE_ONLY, minLength = 8, maxLength = 72, requiredMode = Schema.RequiredMode.REQUIRED)
        @ValidPassword String password,
        @Schema(description = "Họ tên, trim khoảng trắng đầu/cuối.", example = "Nguyễn An", requiredMode = Schema.RequiredMode.REQUIRED)
        @NotBlank(message = "Họ tên không được để trống.")
        @Size(max = 255, message = "Họ tên không vượt quá 255 ký tự.") String fullName,
        @Schema(description = "Số điện thoại tùy chọn.", example = "0901234567", nullable = true)
        @Size(max = 30, message = "Số điện thoại không vượt quá 30 ký tự.") String phone
    ) {
        public Register { email = normalize(email); fullName = fullName == null ? null : fullName.strip(); }
    }
    @Schema(name = "LoginRequest", description = "Đăng nhập bằng email/password; không có username.")
    public record Login(
        @Schema(description = "Email tài khoản được trim/lowercase.", example = "user@example.com", format = "email", requiredMode = Schema.RequiredMode.REQUIRED)
        @NotBlank(message = "Email không được để trống.") @Email(message = "Email không hợp lệ.")
        @Size(max = 255, message = "Email không vượt quá 255 ký tự.") String email,
        @Schema(description = "Mật khẩu hiện tại, tối đa 72 byte UTF-8; không trim.", example = "password123", format = "password", accessMode = Schema.AccessMode.WRITE_ONLY, requiredMode = Schema.RequiredMode.REQUIRED)
        @NotBlank(message = "Mật khẩu không được để trống.")
        @Size(max = 72, message = "Mật khẩu quá dài.") String password
    ) { public Login { email = normalize(email); } }
    @Schema(name = "RefreshRequest", description = "Web gửi {} hoặc không có body, dùng cookie HttpOnly. Mobile bắt buộc gửi refreshToken.")
    public record Refresh(
        @Schema(description = "Chỉ gửi với client mobile. Web không được gửi trường này; token lấy từ cookie.", example = "<opaque-refresh-token>", nullable = true, accessMode = Schema.AccessMode.WRITE_ONLY)
        @Size(max = 128, message = "Refresh token không hợp lệ.") String refreshToken
    ) {}
    @Schema(name = "ChangePasswordRequest", description = "Đổi mật khẩu và thu hồi toàn bộ refresh session.")
    public record ChangePassword(
        @Schema(description = "Mật khẩu hiện tại.", example = "password123", format = "password", accessMode = Schema.AccessMode.WRITE_ONLY, requiredMode = Schema.RequiredMode.REQUIRED)
        @NotBlank(message = "Mật khẩu hiện tại không được để trống.")
        @Size(max = 72, message = "Mật khẩu hiện tại quá dài.") String currentPassword,
        @Schema(description = "Ít nhất 8 ký tự Unicode, tối đa 72 byte UTF-8; không bắt buộc chữ hoa/số/ký tự đặc biệt.", example = "newpassword123", format = "password", accessMode = Schema.AccessMode.WRITE_ONLY, minLength = 8, maxLength = 72, requiredMode = Schema.RequiredMode.REQUIRED)
        @ValidPassword String newPassword
    ) {}
}
