package com.hsmibot.media.api;
import jakarta.validation.constraints.NotBlank; import jakarta.validation.constraints.Size; import io.swagger.v3.oas.annotations.media.Schema;
@Schema(description="Cập nhật trạng thái thường; endpoint này không được xác nhận bytes đã publish.")
public record MediaUploadStatusRequest(@NotBlank @Schema(example="FAILED", allowableValues={"PENDING","UPLOADING","FAILED"}) String status,@Size(max=2000) String error) {}
