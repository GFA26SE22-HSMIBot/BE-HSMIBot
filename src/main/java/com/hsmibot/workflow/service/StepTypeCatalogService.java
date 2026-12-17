package com.hsmibot.workflow.service;

import com.hsmibot.workflow.domain.ActionOwner;
import com.hsmibot.workflow.dto.StepTypeDtos.StepActionView;
import com.hsmibot.workflow.dto.StepTypeDtos.StepFieldView;
import com.hsmibot.workflow.dto.StepTypeDtos.StepTypeView;
import org.springframework.stereotype.Service;
import java.util.*;

@Service
public class StepTypeCatalogService {
    private static final List<String> SEVERITIES = List.of("INFO", "LOW", "MEDIUM", "HIGH", "WARNING", "CRITICAL");
    private final StepCapabilityRegistry execution;

    public StepTypeCatalogService(StepCapabilityRegistry execution) {
        this.execution = execution;
    }

    public List<StepTypeView> list() {
        return List.of(
            type("NAVIGATE", "Điều hướng", action("MOVE_TO_POINT", "Di chuyển robot tới Endpoint trong Map READY của House.", field("endpointKey", "string", true, null, null, null, 255), field("maxSpeed", "number", false, null, 0.01, 0.25, null)),
                action("PATROL_ZONE", "Tuần tra lần lượt các Endpoint của Zone theo thứ tự đã gán (quay về Endpoint đầu khi returnToStart = true); tại mỗi Endpoint Robot đứng yên dwellSeconds giây (mặc định 5, 1..30) rồi tuần tra tiếp; không đọc cảm biến, không nhận diện người, không chụp ảnh. sensors cũ được chấp nhận nhưng bỏ qua. timeoutSeconds (1..120) là giới hạn mỗi chặng.", field("zoneKey", "string", true, null, null, null, 255), field("maxSpeed", "number", false, null, 0.01, 0.25, null), field("sensors", "array", false, List.of("SMOKE", "TEMPERATURE", "HUMIDITY", "AIR_QUALITY")), field("returnToStart", "boolean", false), field("dwellSeconds", "integer", false, null, 1.0, 30.0, null)),
                action("DOCK", "Di chuyển robot tới Endpoint loại CHARGER hoặc PARK. Robot chưa có docking server hay phản hồi tiếp điểm sạc: kết quả chỉ xác nhận đã tới vị trí, charging_verified luôn false.", field("dockEndpointKey", "string", true, null, null, null, 255), field("maxSpeed", "number", false, null, 0.01, 0.25, null))),
            type("SENSE_AND_DETECT", "Cảm nhận và phát hiện", action("ANALYZE_VISION", "Đọc kết quả Vision Worker mới nhất; timeout Step (1..30 s) giới hạn thời gian chờ. FACE_RECOGNITION là thử nghiệm.", field("mode", "string", true, List.of("PERSON_DETECTION", "FACE_DETECTION", "FACE_RECOGNITION", "MOTION")), field("minConfidence", "number", false, null, 0.0, 1.0, null), field("maxAgeSeconds", "integer", false, null, 1.0, 10.0, null)),
                action("READ_ENVIRONMENT", "Lấy mẫu cảm biến Arduino; giá trị thô (ADC/DHT22), chưa hiệu chuẩn.", field("sensors", "array", true, List.of("SMOKE", "TEMPERATURE", "HUMIDITY", "AIR_QUALITY")), field("durationSeconds", "integer", false, null, 1.0, 60.0, null), field("sampleIntervalMs", "integer", false, null, 100.0, 10000.0, null))),
            type("EXECUTE_ACTION", "Thực hiện hành động", action("PLAY_AUDIO", "Đọc một câu bằng WonderEcho (preset đã kiểm chứng) hoặc eSpeak; SIREN chưa hỗ trợ.", field("mode", "string", true, List.of("TTS")), field("content", "string", true, null, null, null, 200))),
            type("NOTIFY", "Thông báo", action("PUSH_ALERT", "Tạo Mission Event và phân phối cảnh báo in-app tới thành viên House.", field("alertType", "string", true, null, null, null, 80), field("severity", "string", true, SEVERITIES), field("message", "string", true, null, null, null, 1000), field("title", "string", false, null, null, null, 255)),
                action("LOG_EVENT", "Ghi Mission Event.", field("eventType", "string", true, null, null, null, 80), field("severity", "string", true, SEVERITIES), field("description", "string", true, null, null, null, 2000), field("title", "string", false, null, null, null, 255))),
            type("CONDITION", "Điều kiện và chờ", action("CHECK_IF", "So sánh output Step trước với giá trị cố định rồi rẽ nhánh về phía sau (CONTINUE, END, FAIL, tên Step hoặc step:<stepId>).", field("leftOperand", "string", true, null, null, null, 200), field("operator", "string", true, List.of("EQ", "NE", "GT", "GTE", "LT", "LTE", "IN", "NOT_IN")), field("rightOperand", "object", true), field("onTrue", "string", true, null, null, null, 255), field("onFalse", "string", true, null, null, null, 255)),
                action("WAIT", "Robot đứng yên chờ duration_seconds giây (1..3600); hủy Mission dừng chờ ngay. Không dùng trong Zone cấm dừng.", field("duration_seconds", "integer", true, null, 1.0, 3600.0, null))),
            type("COMMUNICATE", "Giao tiếp", action("RECEIVE_COMMAND", "Nhận lệnh từ nguồn giao tiếp.", field("input_type", "string", true, List.of("TEXT", "VOICE"))))
        );
    }

    public StepTypeView get(String value) {
        String normalized = value == null ? "" : value.trim().toUpperCase(Locale.ROOT);
        return list().stream().filter(item -> item.stepType().equals(normalized)).findFirst()
            .orElseThrow(() -> new com.hsmibot.common.api.ApiException(org.springframework.http.HttpStatus.NOT_FOUND, "STEP_TYPE_NOT_FOUND", "Không tìm thấy Step Type."));
    }

    private StepTypeView type(String code, String name, StepActionView... actions) { return new StepTypeView(code, name, List.of(actions)); }
    private StepActionView action(String code, String description, StepFieldView... fields) {
        var capability = execution.catalog().stream().filter(item -> item.action().equals(code)).findFirst();
        String owner = capability.map(StepCapabilityRegistry.Capability::owner).orElse(ActionOwner.ROBOT.name());
        boolean executable = capability.map(StepCapabilityRegistry.Capability::executable).orElse(false);
        return new StepActionView(code, owner, executable, description, List.of(fields));
    }
    private StepFieldView field(String name, String type, boolean required) { return field(name, type, required, null, null, null, null); }
    private StepFieldView field(String name, String type, boolean required, List<String> values) { return field(name, type, required, values, null, null, null); }
    private StepFieldView field(String name, String type, boolean required, List<String> values, Double min, Double max, Integer maxLength) { return new StepFieldView(name, type, required, values == null ? List.of() : values, min, max, maxLength); }
}
