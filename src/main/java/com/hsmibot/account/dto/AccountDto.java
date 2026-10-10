package com.hsmibot.account.dto;

import com.hsmibot.account.entity.Account;
import jakarta.validation.constraints.*;
import java.time.LocalDateTime;
import io.swagger.v3.oas.annotations.media.Schema;

public final class AccountDto {
    private AccountDto() {}
    @Schema(name = "AccountProfile", description = "Thông tin Account; không có password hash hoặc role. Thời gian biểu diễn theo UTC.")
    public record Profile(
        @Schema(description = "Định danh Account.", example = "1", requiredMode = Schema.RequiredMode.REQUIRED) Long accountId,
        @Schema(description = "Email đã chuẩn hóa, chưa cho phép thay đổi.", example = "user@example.com", format = "email", requiredMode = Schema.RequiredMode.REQUIRED) String email,
        @Schema(description = "Họ tên.", example = "Nguyễn An", requiredMode = Schema.RequiredMode.REQUIRED) String fullName,
        @Schema(description = "Số điện thoại tùy chọn.", example = "0901234567", nullable = true) String phone,
        @Schema(description = "URL ảnh đại diện tùy chọn.", example = "https://example.com/avatar.png", nullable = true) String avatarUrl,
        @Schema(description = "Trạng thái Account, không phải role.", allowableValues = {"ACTIVE", "SUSPENDED"}, example = "ACTIVE", requiredMode = Schema.RequiredMode.REQUIRED) String status,
        @Schema(description = "Thời điểm tạo theo UTC, không chứa offset trong JSON.", example = "2026-10-10T04:00:00") LocalDateTime createdAt,
        @Schema(description = "Thời điểm cập nhật theo UTC.", example = "2026-10-10T04:00:00") LocalDateTime updatedAt) {
        public static Profile from(Account a) {
            return new Profile(a.getAccountId(), a.getEmail(), a.getFullName(), a.getPhone(),
                a.getAvatarUrl(), a.getStatus(), a.getCreatedAt(), a.getUpdatedAt());
        }
    }
    @Schema(name = "UpdateProfileRequest", description = "PUT thay thế các field editable; bỏ qua/null phone hoặc avatarUrl sẽ xóa giá trị.")
    public record Update(
        @Schema(description = "Họ tên mới, bắt buộc và được trim.", example = "Nguyễn An", requiredMode = Schema.RequiredMode.REQUIRED)
        @NotBlank(message = "Họ tên không được để trống.")
        @Size(max = 255, message = "Họ tên không vượt quá 255 ký tự.") String fullName,
        @Schema(description = "Số điện thoại mới; null/bỏ qua để xóa.", example = "0901234567", nullable = true)
        @Size(max = 30, message = "Số điện thoại không vượt quá 30 ký tự.") String phone,
        @Schema(description = "URL HTTP/HTTPS có sẵn; null/bỏ qua để xóa. Chưa upload ảnh.", example = "https://example.com/avatar.png", nullable = true)
        @Size(max = 255, message = "URL ảnh không vượt quá 255 ký tự.")
        @Pattern(regexp = "^$|https?://[^\\s]+", message = "Ảnh đại diện phải là URL HTTP hoặc HTTPS.") String avatarUrl
    ) { public Update { fullName = fullName == null ? null : fullName.strip(); } }
}
