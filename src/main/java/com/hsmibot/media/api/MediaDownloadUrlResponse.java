package com.hsmibot.media.api;
import io.swagger.v3.oas.annotations.media.Schema;
import java.time.LocalDateTime;
@Schema(description="URL tạm thời tới media private; không chứa service-role key.")
public record MediaDownloadUrlResponse(String url, LocalDateTime expiresAt) {}
