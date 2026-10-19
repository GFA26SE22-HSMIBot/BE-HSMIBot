package com.hsmibot.workflow.library;
import com.hsmibot.workflow.dto.WorkflowDtos.*;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.util.*;
public final class LibraryDtos {
    @Schema(description="Definition dùng chung, không chứa ID hoặc dữ liệu House")
    public record DefinitionWrite(@NotBlank @Pattern(regexp="[a-z][a-z0-9-]{0,99}") @Schema(description="Key duy nhất",example="patrol-house") String key,
        @NotBlank @Size(max=255) @Schema(description="Tên thư viện",example="Tuần tra nhà") String name) {}
    public enum ParameterType { STRING, INTEGER, NUMBER, BOOLEAN, ENDPOINT_KEY, ZONE_KEY }
    @Schema(description="Task và step của thư viện; hiện hỗ trợ NAVIGATE theo capability backend")
    public record Task(@NotNull @Valid TaskWrite task,@NotEmpty @Size(max=100) List<@NotNull @Valid StepWrite> steps) {}
    @Schema(description="Nội dung Version. staticConfig có thể dùng object {\"$parameter\":\"name\"}; parameter ENDPOINT_KEY/ZONE_KEY được resolve và kiểm tra trong House. Không hỗ trợ liên kết output theo step ID trong thư viện v1.")
    public record Blueprint(@NotNull @Valid WorkflowWrite workflow,@NotEmpty @Size(max=100) List<@NotNull @Valid Task> tasks,
        @NotNull @Size(max=100) Map<@Pattern(regexp="[A-Za-z][A-Za-z0-9_]{0,63}") String,@NotNull ParameterType> parameters) {}
    @Schema(description="Binding một Version PUBLISHED cho House; cập nhật tạo bản Workflow House mới, không sửa lịch sử")
    public record BindingWrite(@NotNull @Positive @Schema(description="ID Version đã phát hành",example="1") Long versionId,
        @NotNull @Schema(description="Đúng tập parameter của Version, tối đa 32 KiB") Map<String,Object> parameters,
        @Schema(description="Cho phép chạy Binding",example="true") boolean enabled,
        @Schema(description="Cho MEMBER chạy và điều khiển Mission tự tạo",example="false") boolean memberExecutionEnabled,
        @Min(0) @Schema(description="Revision chống ghi đè, 0 khi tạo",example="0") long revision) {}
}
