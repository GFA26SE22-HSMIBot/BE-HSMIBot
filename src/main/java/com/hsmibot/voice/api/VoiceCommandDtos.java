package com.hsmibot.voice.api;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;

import java.util.List;

public final class VoiceCommandDtos {
    private VoiceCommandDtos() {}

    @Schema(name = "AssistantActivity", description = "Trạng thái robot khi mở trợ lý. Chỉ người được xem nhật ký mới nhận chi tiết nhiệm vụ.")
    public record Activity(
            @Schema(description = "Robot có nhiệm vụ chưa kết thúc", example = "true", requiredMode = Schema.RequiredMode.REQUIRED) boolean busy,
            @Schema(description = "Nhiệm vụ hiện tại nếu được phép xem", nullable = true) com.hsmibot.mission.api.MissionDtos.View mission) {}

    @Schema(name = "AssistantActivityResponse")
    public record ActivityResponse(Activity data) {}

    @Schema(description = "Transcript đã được Web nhận dạng; robotId và workflowId tùy chọn để Backend tạo và bắt đầu Mission qua MissionService.")
    public record Request(
            @NotBlank @Size(max = 1000) @Schema(description = "Câu lệnh đã nhận dạng", example = "tuần tra phòng ngủ số một") String transcript,
            @Schema(description = "Xác nhận yêu cầu cần xác nhận", example = "false") boolean confirmed,
            @Size(max = 80) @Schema(description = "ID lựa chọn trả về trong lần phân tích trước") String selectedOptionId,
            @Size(max = 12) @Schema(description = "Danh sách vị trí đã chọn theo thứ tự thực hiện") List<@Size(max = 80) String> selectedOptionIds,
            @Positive @Schema(description = "Robot đích trong House; cần có cùng workflowId để tạo và bắt đầu Mission", example = "7") Long robotId,
            @Positive @Schema(description = "Workflow ACTIVE cần chạy cho lệnh đã phân tích", example = "12") Long workflowId,
            @Size(max = 200) @Schema(description = "Nội dung OWNER xác nhận để Robot đọc qua loa (TTS)", example = "Xin chào, tôi đang tuần tra.") String speechText,
            @Schema(description = "Chỉ phân tích/chuẩn bị; không tạo Mission. FE dùng trước chuỗi tự định vị và xác nhận localization.") boolean prepareOnly,
            @Size(max = 64) @Schema(description = "Mã tương quan xuyên suốt một yêu cầu hội thoại") String correlationId,
            @Positive @Schema(description = "Mission hiện tại được người dùng xác nhận hủy") Long cancelMissionId,
            @Schema(description = "Xác nhận rõ ràng cho phép gửi yêu cầu hủy Mission hiện tại") boolean cancelConfirmed,
            @Schema(description = "Người dùng từ chối hủy Mission đang chạy") boolean cancelDeclined
    ) {
        public Request(String transcript, boolean confirmed, String selectedOptionId) {
            this(transcript, confirmed, selectedOptionId, null, null, null, null, false, null, null, false, false);
        }
        public Request(String transcript, boolean confirmed, String selectedOptionId, Long robotId, Long workflowId) {
            this(transcript, confirmed, selectedOptionId, null, robotId, workflowId, null, false, null, null, false, false);
        }
        public Request(String transcript, boolean confirmed, String selectedOptionId, Long robotId, Long workflowId, String speechText) {
            this(transcript, confirmed, selectedOptionId, null, robotId, workflowId, speechText, false, null, null, false, false);
        }
        public Request(String transcript, boolean confirmed, String selectedOptionId, List<String> selectedOptionIds, Long robotId, Long workflowId, String speechText) {
            this(transcript, confirmed, selectedOptionId, selectedOptionIds, robotId, workflowId, speechText, false, null, null, false, false);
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
            @Schema(description = "Nội dung Robot sẽ đọc; trả về để OWNER xác nhận/chỉnh sửa", example = "Xin chào") String speechText,
            @Schema(description = "ANALYZING, NEEDS_CLARIFICATION, AWAITING_CANCELLATION_CONFIRMATION, CANCELLING, CANCELLATION_DECLINED, CANCELLATION_CONFIRMED, CANCELLATION_FAILED, LOCALIZING, LOCALIZATION_REJECTED, LOCALIZATION_CONFIRMED, EXECUTING, COMPLETED, FAILED") String stage,
            @Schema(description = "Mã tương quan chung cho các bước của một yêu cầu hội thoại") String correlationId,
            @Schema(description = "Gợi ý bước tiếp theo cho giao diện người dùng") String nextAction
            , ActiveMission activeMission,
            @Schema(description = "Robot được tự chọn khi House chỉ có một Robot khả dụng") Long robotId
    ) {
        public Response(String status, String intent, ResolvedTarget resolvedTarget, String message, List<Option> options,
                        String executionState, Long missionId, String missionStatus, String speechText, String stage,
                        String correlationId, String nextAction, ActiveMission activeMission) {
            this(status, intent, resolvedTarget, message, options, executionState, missionId, missionStatus, speechText,
                    stage, correlationId, nextAction, activeMission, null);
        }
        public Response(String status, String intent, ResolvedTarget resolvedTarget, String message, List<Option> options,
                        String executionState, Long missionId, String missionStatus, String speechText) {
            this(status, intent, resolvedTarget, message, options, executionState, missionId, missionStatus, speechText,
                    stageFor(status, executionState), null, null, null);
        }
        private static String stageFor(String status, String executionState) {
            if ("NEEDS_CLARIFICATION".equals(status)) return "NEEDS_CLARIFICATION";
            if ("NEEDS_CANCELLATION_CONFIRMATION".equals(status)) return "AWAITING_CANCELLATION_CONFIRMATION";
            if ("CANCELLATION_PENDING".equals(status)) return "CANCELLING";
            if ("CANCELLATION_DECLINED".equals(status)) return "CANCELLATION_DECLINED";
            if ("CANCELLATION_CONFIRMED".equals(status)) return "CANCELLATION_CONFIRMED";
            if ("CANCELLATION_FAILED".equals(status)) return "CANCELLATION_FAILED";
            if ("NEEDS_CONFIRMATION".equals(status)) return "AWAITING_CONFIRMATION";
            if ("READY_FOR_LOCALIZATION".equals(status)) return "LOCALIZING";
            if ("REJECTED".equals(status) || "FAILED".equals(executionState)) return "FAILED";
            if ("COMPLETED".equals(executionState)) return "COMPLETED";
            if ("QUEUED".equals(executionState) || "RUNNING".equals(executionState)) return "EXECUTING";
            return "ANALYZING";
        }
    }

    public record ResolvedTarget(String id, String name, String type) {}
    public record ActiveMission(Long id, Long robotId, String name, String status) {}
    public record Option(String id, String label, String type, String parentZoneId, String parentZoneLabel) {
        public Option(String id, String label, String type) { this(id, label, type, null, null); }
    }
}
