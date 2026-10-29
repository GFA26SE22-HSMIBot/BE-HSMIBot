package com.hsmibot.media.api;
import io.swagger.v3.oas.annotations.media.Schema;
import java.time.LocalDateTime;
@Schema(description="URL tạm thời tới media private; không chứa service-role key.")
public record MediaDownloadUrlResponse(
    @Schema(description="Signed URL tới object private; chỉ chia sẻ với người được phép, không chứa service-role key", example="https://storage.example.test/signed/media", format="uri", requiredMode=Schema.RequiredMode.REQUIRED) String url,
    @Schema(description="Thời điểm hết hạn UTC, không phụ thuộc múi giờ máy chủ", type="string", format="date-time", example="2026-10-29T12:00:00", requiredMode=Schema.RequiredMode.REQUIRED) LocalDateTime expiresAt) {}
