package com.hsmibot.media.api;
import jakarta.validation.constraints.NotBlank; import jakarta.validation.constraints.Size; import io.swagger.v3.oas.annotations.media.Schema;
@Schema(description="Cập nhật trạng thái upload metadata; không upload bytes.")
public record MediaUploadStatusRequest(@NotBlank @Schema(example="AVAILABLE", allowableValues={"PENDING","UPLOADING","AVAILABLE","FAILED","DELETED"}) String status,@Size(max=2000) String error) {}
