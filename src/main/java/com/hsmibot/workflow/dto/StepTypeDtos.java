package com.hsmibot.workflow.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;

public final class StepTypeDtos {
    private StepTypeDtos() {}

    @Schema(name = "StepTypeView", description = "Một Step Type và các Action được phép.")
    public record StepTypeView(
        @Schema(description = "Mã Step Type chuẩn hóa.", example = "NAVIGATE") String stepType,
        @Schema(description = "Tên hiển thị tiếng Việt.", example = "Điều hướng") String displayName,
        @Schema(description = "Các Action thuộc Step Type.") List<StepActionView> actions) {}

    @Schema(name = "StepActionView", description = "Action, nơi thực thi và schema tham số.")
    public record StepActionView(
        @Schema(description = "Mã Action chuẩn hóa.", example = "MOVE_TO_POINT") String action,
        @Schema(description = "Nơi chịu trách nhiệm thực thi.", example = "ROBOT") String owner,
        @Schema(description = "Backend đã đăng ký handler thực thi Action.", example = "true") boolean executable,
        @Schema(description = "Mô tả ngắn.", example = "Di chuyển robot tới Endpoint.") String description,
        @Schema(description = "Các trường tham số của Action.") List<StepFieldView> fields) {}

    @Schema(name = "StepFieldView", description = "Một trường trong schema tham số Action.")
    public record StepFieldView(
        @Schema(description = "Tên trường JSON trong staticConfig; MOVE_TO_POINT dùng endpointKey và maxSpeed.", example = "endpointKey") String name,
        @Schema(description = "Kiểu JSON.", example = "string") String type,
        @Schema(description = "Có bắt buộc hay không.", example = "true") boolean required,
        @Schema(description = "Các giá trị được chấp nhận, nếu là enum.", example = "[\"ZIGZAG\",\"WALL_FOLLOWING\"]") List<String> allowedValues,
        @Schema(description = "Giá trị nhỏ nhất, nếu có.", example = "0.01") Double minimum,
        @Schema(description = "Giá trị lớn nhất, nếu có; maxSpeed không vượt quá 0,25 m/s.", example = "0.25") Double maximum,
        @Schema(description = "Độ dài tối đa, nếu có.", example = "500") Integer maxLength) {}
}
