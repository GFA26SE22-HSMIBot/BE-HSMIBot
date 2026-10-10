package com.hsmibot.common.api;

import java.util.Map;
import io.swagger.v3.oas.annotations.media.Schema;

@Schema(description = "Envelope lỗi thống nhất. Không trả stack trace hoặc secrets.")
public record ApiError(
    @Schema(description = "Mã lỗi tiếng Anh dùng cho xử lý phía client.", example = "VALIDATION_FAILED", requiredMode = Schema.RequiredMode.REQUIRED) String code,
    @Schema(description = "Thông báo tiếng Việt.", example = "Thông tin không hợp lệ.", requiredMode = Schema.RequiredMode.REQUIRED) String message,
    @Schema(description = "Lỗi theo tên field khi validation thất bại; trường hợp khác là {}.", example = "{\"email\":\"Email không hợp lệ.\"}", requiredMode = Schema.RequiredMode.REQUIRED) Map<String, String> fieldErrors) {
    public ApiError(String code, String message) { this(code, message, Map.of()); }
}
