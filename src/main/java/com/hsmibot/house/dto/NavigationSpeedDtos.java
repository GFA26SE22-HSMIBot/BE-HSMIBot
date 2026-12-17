package com.hsmibot.house.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotNull;

public final class NavigationSpeedDtos {
    private NavigationSpeedDtos() {}

    @Schema(name = "NavigationSpeedView", description = "Tốc độ nhiệm vụ của House. Khi chưa lưu, trả về mặc định hiện tại.")
    public record View(
            @Schema(description = "ID House.", example = "1") Long houseId,
            @Schema(description = "Tốc độ di chuyển khu vực thường, m/s.", example = "0.20") double normalMaxLinear,
            @Schema(description = "Tốc độ xoay khu vực thường, rad/s.", example = "0.50") double normalMaxAngular,
            @Schema(description = "Tốc độ di chuyển khu vực giới hạn tốc độ, m/s.", example = "0.15") double restrictedMaxLinear,
            @Schema(description = "Tốc độ xoay khu vực giới hạn tốc độ, rad/s.", example = "0.50") double restrictedMaxAngular) {}

    @Schema(name = "NavigationSpeedWrite", description = "OWNER lưu bốn giá trị tốc độ nhiệm vụ.")
    public record Write(
            @NotNull @DecimalMin("0.05") @DecimalMax("0.25")
            @Schema(description = "Tốc độ di chuyển khu vực thường, 0.05–0.25 m/s.", example = "0.20", requiredMode = Schema.RequiredMode.REQUIRED)
            Double normalMaxLinear,
            @NotNull @DecimalMin("0.10") @DecimalMax("0.50")
            @Schema(description = "Tốc độ xoay khu vực thường, 0.10–0.50 rad/s.", example = "0.50", requiredMode = Schema.RequiredMode.REQUIRED)
            Double normalMaxAngular,
            @NotNull @DecimalMin("0.05") @DecimalMax("0.25")
            @Schema(description = "Tốc độ di chuyển khu vực giới hạn, 0.05–0.25 m/s và không cao hơn khu vực thường.", example = "0.15", requiredMode = Schema.RequiredMode.REQUIRED)
            Double restrictedMaxLinear,
            @NotNull @DecimalMin("0.10") @DecimalMax("0.50")
            @Schema(description = "Tốc độ xoay khu vực giới hạn, 0.10–0.50 rad/s và không cao hơn khu vực thường.", example = "0.50", requiredMode = Schema.RequiredMode.REQUIRED)
            Double restrictedMaxAngular) {}
}
