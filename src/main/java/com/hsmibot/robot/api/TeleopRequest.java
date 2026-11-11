package com.hsmibot.robot.api;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;

@Schema(description = "Lệnh vận tốc Teleop lái Robot trong thời gian thực.")
public record TeleopRequest(
    @Schema(description = "Vận tốc dài tiến/lùi (m/s). Hard ceiling [-0.50, 0.50]; Robot có thể cấu hình thấp hơn.", example = "0.15")
    @NotNull(message = "linearX không được null")
    @DecimalMin(value = "-0.50", message = "linearX tối thiểu là -0.50 m/s")
    @DecimalMax(value = "0.50", message = "linearX tối đa là 0.50 m/s")
    Double linearX,

    @Schema(description = "Vận tốc góc xoay trái/phải (rad/s). Giới hạn [-0.80, 0.80]; Robot có thể báo trần thấp hơn.", example = "0.35")
    @NotNull(message = "angularZ không được null")
    @DecimalMin(value = "-0.80", message = "angularZ tối thiểu là -0.80 rad/s")
    @DecimalMax(value = "0.80", message = "angularZ tối đa là 0.80 rad/s")
    Double angularZ,

    @Schema(description = "Mã robot mục tiêu (bắt buộc khi House có nhiều Robot)", example = "1")
    Long robotId,

    @Schema(description = "Phiên điều khiển do Web sinh; một Robot chỉ có một phiên còn sống.", example = "web-7a8f9c20")
    @NotNull @Size(min = 1, max = 64) String sessionId,

    @Schema(description = "Số thứ tự tăng dần trong phiên; chống phát lại.", example = "12")
    @NotNull @PositiveOrZero Long sequence
) {}
