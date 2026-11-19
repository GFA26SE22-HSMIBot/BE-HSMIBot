package com.hsmibot.face.dto;
import com.hsmibot.face.entity.*;
import jakarta.validation.constraints.*;
import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;
public final class FaceDtos {
 private FaceDtos() {}
 @Schema(name="FaceStatusRequest")
 public record StatusWrite(@Schema(description="Chỉ ACTIVE hoặc INACTIVE; ACTIVE cần ảnh và membership hoạt động",allowableValues={"ACTIVE","INACTIVE"})
   @NotBlank(message="Không được để trống.") @Pattern(regexp="ACTIVE|INACTIVE",message="Chỉ nhận ACTIVE hoặc INACTIVE.") String status) {}
 @Schema(name="FaceImageView")
 public record ImageView(@Schema(description="ID ảnh, không phải storage key") Long imageId,
   @Schema(description="ID profile") Long faceProfileId, @Schema(description="MIME đã kiểm tra") String contentType,
   @Schema(description="Kích thước ảnh đã chuẩn hóa") long sizeBytes,
   @Schema(description="Chiều rộng") int width, @Schema(description="Chiều cao") int height) {
   public static ImageView of(FaceImage i) { return new ImageView(i.getImageId(),i.getProfile().getFaceProfileId(),
     i.getContentType(),i.getSizeBytes(),i.getWidth(),i.getHeight()); }
 }
 @Schema(name="FaceProfileView")
 public record ProfileView(@Schema(description="ID profile") Long faceProfileId,
   @Schema(description="ID người trong nhà") Long houseMemberId, @Schema(description="Trạng thái nghiệp vụ, không phải kết quả AI") FaceStatus status,
   @Schema(description="Cần OWNER xác nhận kích hoạt sau rời/bị loại") boolean requiresOwnerActivation,
   @Schema(description="READY, PENDING hoặc REJECTED của bộ đăng ký mới nhất") String enrollmentStatus,
   @Schema(description="Mã lỗi ảnh khi retry bị từ chối; không chứa dữ liệu nhạy cảm") String enrollmentErrorCode,
   @Schema(description="Ảnh AVAILABLE, không có URL public/embedding/storage key") List<ImageView> images) {}
 @Schema(name="FaceDeleteAccepted")
 public record DeleteView(@Schema(description="ID ảnh") Long imageId,
   @Schema(description="Đã chặn truy cập; dọn file chạy nền",example="DELETING") String status) {}
}
