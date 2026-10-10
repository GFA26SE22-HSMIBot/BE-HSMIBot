package com.hsmibot.common.api;
import io.swagger.v3.oas.annotations.media.Schema;

@Schema(description = "Envelope thành công; HTTP status thể hiện kết quả, dữ liệu nằm trong data.")
public record ApiResponse<T>(@Schema(description = "Dữ liệu kết quả.") T data) {
    public static <T> ApiResponse<T> of(T data) { return new ApiResponse<>(data); }
}
