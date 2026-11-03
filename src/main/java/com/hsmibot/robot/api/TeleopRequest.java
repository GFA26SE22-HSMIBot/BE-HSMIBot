package com.hsmibot.robot.api;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotNull;

@Schema(description = "Lệnh vận tốc Teleop lái Robot trong thời gian thực.")
public record TeleopRequest(
    @Schema(description = "Vận tốc dài tiến/lùi (m/s). Giới hạn [-0.20, 0.20]", example = "0.15")
    @NotNull(message = "linearX không được null")
    @DecimalMin(value = "-0.20", message = "linearX tối thiểu là -0.20 m/s")
    @DecimalMax(value = "0.20", message = "linearX tối đa là 0.20 m/s")
    Double linearX,

    @Schema(description = "Vận tốc góc xoay trái/phải (rad/s). Giới hạn [-0.50, 0.50]", example = "0.35")
    @NotNull(message = "angularZ không được null")
    @DecimalMin(value = "-0.50", message = "angularZ tối thiểu là -0.50 rad/s")
    @DecimalMax(value = "0.50", message = "angularZ tối đa là 0.50 rad/s")
    Double angularZ,

    @Schema(description = "Mã robot mục tiêu (tùy chọn)", example = "1")
    Long robotId
) {}
