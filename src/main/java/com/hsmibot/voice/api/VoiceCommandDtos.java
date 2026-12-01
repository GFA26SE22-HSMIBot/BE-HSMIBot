package com.hsmibot.voice.api;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;

import java.util.List;

public final class VoiceCommandDtos {
    private VoiceCommandDtos() {}

    @Schema(description = "Transcript đã được Web nhận dạng; robotId và workflowId tùy chọn để Backend tạo và bắt đầu Mission qua MissionService.")
    public record Request(
            @NotBlank @Size(max = 1000) @Schema(description = "Câu lệnh đã nhận dạng", example = "tuần tra phòng ngủ số một") String transcript,
            @Schema(description = "Xác nhận yêu cầu cần xác nhận", example = "false") boolean confirmed,
            @Size(max = 80) @Schema(description = "ID lựa chọn trả về trong lần phân tích trước") String selectedOptionId,
            @Size(max = 12) @Schema(description = "Danh sách vị trí đã chọn theo thứ tự thực hiện") List<@Size(max = 80) String> selectedOptionIds,
            @Positive @Schema(description = "Robot đích trong House; cần có cùng workflowId để tạo và bắt đầu Mission", example = "7") Long robotId,
            @Positive @Schema(description = "Workflow ACTIVE cần chạy cho lệnh đã phân tích", example = "12") Long workflowId,
            @Size(max = 200) @Schema(description = "Nội dung OWNER xác nhận để Robot đọc qua loa (TTS)", example = "Xin chào, tôi đang tuần tra.") String speechText
    ) {
        public Request(String transcript, boolean confirmed, String selectedOptionId) {
            this(transcript, confirmed, selectedOptionId, null, null, null, null);
        }
        public Request(String transcript, boolean confirmed, String selectedOptionId, Long robotId, Long workflowId) {
            this(transcript, confirmed, selectedOptionId, null, robotId, workflowId, null);
        }
        public Request(String transcript, boolean confirmed, String selectedOptionId, Long robotId, Long workflowId, String speechText) {
            this(transcript, confirmed, selectedOptionId, null, robotId, workflowId, speechText);
        }
    }

    @Schema(description = "Kết quả phân tích transcript và trạng thái Mission nếu request có đủ robotId/workflowId.")
    public record Response(
            @Schema(description = "ACCEPTED, NEEDS_CLARIFICATION, NEEDS_CONFIRMATION hoặc REJECTED", example = "ACCEPTED") String status,
            @Schema(description = "PATROL_LOCATION, INSPECT_LOCATION, GO_TO_LOCATION hoặc RETURN_TO_DOCK", example = "PATROL_LOCATION") String intent,
            ResolvedTarget resolvedTarget,
            String message,
            List<Option> options,
            @Schema(description = "NOT_DISPATCHED nếu mới phân tích; nếu đã gửi qua MissionService thì phản ánh trạng thái Mission") String executionState,
            @Schema(description = "ID Mission nếu Backend đã tạo Mission", example = "101") Long missionId,
            @Schema(description = "Trạng thái Mission gần nhất", example = "RUNNING") String missionStatus,
            @Schema(description = "Nội dung Robot sẽ đọc; trả về để OWNER xác nhận/chỉnh sửa", example = "Xin chào") String speechText
    ) {}

    public record ResolvedTarget(String id, String name, String type) {}
    public record Option(String id, String label, String type, String parentZoneId, String parentZoneLabel) {
        public Option(String id, String label, String type) { this(id, label, type, null, null); }
    }
}
