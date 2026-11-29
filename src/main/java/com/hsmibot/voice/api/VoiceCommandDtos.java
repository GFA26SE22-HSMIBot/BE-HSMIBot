package com.hsmibot.voice.api;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

import java.util.List;

public final class VoiceCommandDtos {
    private VoiceCommandDtos() {}

    @Schema(description = "Transcript đã được Web nhận dạng; API chỉ phân tích và không gửi lệnh xuống Robot trong bước này.")
    public record Request(
            @NotBlank @Size(max = 1000) @Schema(description = "Câu lệnh đã nhận dạng", example = "tuần tra phòng ngủ số một") String transcript,
            @Schema(description = "Xác nhận yêu cầu cần xác nhận", example = "false") boolean confirmed,
            @Size(max = 80) @Schema(description = "ID lựa chọn trả về trong lần phân tích trước") String selectedOptionId
    ) {}

    @Schema(description = "Kết quả phân tích transcript; executionState cho biết lệnh có được dispatch chưa.")
    public record Response(
            @Schema(description = "ACCEPTED, NEEDS_CLARIFICATION, NEEDS_CONFIRMATION hoặc REJECTED", example = "ACCEPTED") String status,
            @Schema(description = "PATROL_LOCATION, INSPECT_LOCATION, GO_TO_LOCATION hoặc RETURN_TO_DOCK", example = "PATROL_LOCATION") String intent,
            ResolvedTarget resolvedTarget,
            String message,
            List<Option> options,
            @Schema(description = "Bước 2 chỉ phân tích, luôn là NOT_DISPATCHED") String executionState
    ) {}

    public record ResolvedTarget(String id, String name, String type) {}
    public record Option(String id, String label, String type) {}
}
