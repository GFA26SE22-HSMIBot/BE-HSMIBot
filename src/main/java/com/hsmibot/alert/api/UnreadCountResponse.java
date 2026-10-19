package com.hsmibot.alert.api;
import io.swagger.v3.oas.annotations.media.Schema;
@Schema(description="Số cảnh báo chưa đọc của account hiện tại.")
public record UnreadCountResponse(long unreadCount) {}
