package com.hsmibot.account.dto;

import com.hsmibot.account.entity.Account;
import com.hsmibot.account.entity.AccountStatus;
import jakarta.validation.constraints.*;
import java.time.LocalDateTime;
import io.swagger.v3.oas.annotations.media.Schema;

public final class AccountDto {
    private AccountDto() {}
    @Schema(name = "AccountProfile", description = "Thông tin Account; không có password hash; systemRole không phải quyền House. Thời gian biểu diễn theo UTC.")
    public record Profile(
        @Schema(description = "Định danh Account.", example = "1", requiredMode = Schema.RequiredMode.REQUIRED) Long accountId,
        @Schema(description = "Email đã chuẩn hóa, chưa cho phép thay đổi.", example = "user@example.com", format = "email", requiredMode = Schema.RequiredMode.REQUIRED) String email,
        @Schema(description = "Họ tên.", example = "Nguyễn An", requiredMode = Schema.RequiredMode.REQUIRED) String fullName,
        @Schema(description = "Số điện thoại tùy chọn.", example = "0901234567", nullable = true) String phone,
        @Schema(description = "URL ảnh đại diện tùy chọn.", example = "https://example.com/avatar.png", nullable = true) String avatarUrl,
        @Schema(description = "Vòng đời Account: hoạt động, vô hiệu hóa hoặc chờ xác minh; không phải role.", allowableValues = {"ACTIVE", "INACTIVE", "PENDING_VERIFICATION"}, example = "ACTIVE", requiredMode = Schema.RequiredMode.REQUIRED) AccountStatus status,
        @Schema(description = "Email đã xác minh; bắt buộc trước khi đăng nhập.", example = "true", requiredMode = Schema.RequiredMode.REQUIRED) boolean emailVerified,
        @Schema(description = "Thời điểm xác minh email theo UTC.", format = "date-time", nullable = true) java.time.Instant emailVerifiedAt,
        @Schema(description = "Account có mật khẩu; Account chỉ dùng Google có giá trị false.", example = "true", requiredMode = Schema.RequiredMode.REQUIRED) boolean hasPassword,
        @Schema(description="Vai trò hệ thống; quyền House lấy từ HouseMember", allowableValues={"USER","ADMIN"}, example="USER") com.hsmibot.account.entity.SystemRole systemRole,
        @Schema(description = "Thời điểm tạo theo UTC, không chứa offset trong JSON.", example = "2026-10-10T04:00:00") LocalDateTime createdAt,
        @Schema(description = "Thời điểm cập nhật theo UTC.", example = "2026-10-10T04:00:00") LocalDateTime updatedAt) {
        public static Profile from(Account a) {
            return new Profile(a.getAccountId(), a.getEmail(), a.getFullName(), a.getPhone(),
                a.getAvatarUrl(), a.getStatus(), a.getEmailVerifiedAt() != null, a.getEmailVerifiedAt(),
                a.getPasswordHash() != null, a.getSystemRole(), a.getCreatedAt(), a.getUpdatedAt());
        }
    }
    @Schema(name = "UpdateProfileRequest", description = "PUT thay thế các field editable; bỏ qua/null phone hoặc avatarUrl sẽ xóa giá trị.")
    public record Update(
        @Schema(description = "Họ tên mới, bắt buộc và được trim.", example = "Nguyễn An", requiredMode = Schema.RequiredMode.REQUIRED)
        @NotBlank(message = "Họ tên không được để trống.")
        @Size(max = 255, message = "Họ tên không vượt quá 255 ký tự.") String fullName,
        @Schema(description = "Số điện thoại mới; null/bỏ qua để xóa.", example = "0901234567", nullable = true)
        @Size(max = 30, message = "Số điện thoại không vượt quá 30 ký tự.") String phone,
        @Schema(description = "URL ảnh đại diện HTTP/HTTPS hoặc ảnh đã tải lên (/api/accounts/avatars/...); null/bỏ qua để xóa.", example = "https://example.com/avatar.png", nullable = true)
        @Size(max = 255, message = "URL ảnh không vượt quá 255 ký tự.")
        @Pattern(regexp = "^$|/api/accounts/avatars/account-[1-9][0-9]{0,18}-[a-f0-9-]{36}\\.(jpg|png)|https?://[^\\s]+", message = "Ảnh đại diện phải là URL HTTP/HTTPS hoặc ảnh đã tải lên.") String avatarUrl
    ) { public Update { fullName = fullName == null ? null : fullName.strip(); } }

    @Schema(name = "AvatarBase64Request", description = "Tải ảnh đại diện dạng Data URL hoặc Base64 (JPG/PNG, tối đa 5 MB).")
    public record AvatarBase64Request(
        @Schema(description = "Chuỗi Data URL hoặc Base64 của ảnh.", requiredMode = Schema.RequiredMode.REQUIRED)
        @NotBlank(message = "Dữ liệu ảnh không được để trống.") String dataUrl
    ) {}
}
