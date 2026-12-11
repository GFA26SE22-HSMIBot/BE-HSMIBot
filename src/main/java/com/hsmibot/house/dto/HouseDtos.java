package com.hsmibot.house.dto;

import com.hsmibot.house.entity.*;
import jakarta.validation.constraints.*;
import io.swagger.v3.oas.annotations.media.Schema;
import java.time.*;
import java.math.BigDecimal;
import java.util.*;
import org.springframework.data.domain.Page;

public final class HouseDtos {
    private HouseDtos() {}
    @Schema(name="HouseWriteRequest")
    public record HouseWrite(
        @Schema(description="Tên nhà bắt buộc, được trim.",example="Nhà gia đình") @NotBlank(message="Không được để trống.") @Size(max=255,message="Không vượt quá 255 ký tự.") String houseName,
        @Schema(description="Địa chỉ; null để xóa khi PUT.",nullable=true) @Size(max=255,message="Không vượt quá 255 ký tự.") String address,
        @Schema(description="Mô tả; null để xóa khi PUT.",nullable=true) @Size(max=2000,message="Không vượt quá 2000 ký tự.") String description) {
        public HouseWrite { houseName=houseName==null?null:houseName.strip(); }
    }
    @Schema(name="MemberWriteRequest")
    public record MemberWrite(@Schema(description="Tên người trong nhà; không liên kết Account qua request này.",example="Bé An")
        @NotBlank(message="Không được để trống.") @Size(max=255,message="Không vượt quá 255 ký tự.") String displayName) {
        public MemberWrite { displayName=displayName==null?null:displayName.strip(); }
    }
    @Schema(name="HouseView")
    public record HouseView(@Schema(description="ID nhà") Long houseId,
        @Schema(description="Tên nhà") String houseName, @Schema(description="Địa chỉ") String address,
        @Schema(description="Mô tả") String description, @Schema(description="Trạng thái nhà",allowableValues="ACTIVE") String status) {
        public static HouseView of(House h) { return new HouseView(h.getHouseId(),h.getHouseName(),h.getAddress(),h.getDescription(),h.getStatus()); }
    }
    @Schema(name="HouseMemberView")
    public record MemberView(@Schema(description="ID membership") Long houseMemberId,
        @Schema(description="ID Account; người không có tài khoản là null",nullable=true) Long accountId,
        @Schema(description="Tên người trong nhà") String displayName,
        @Schema(description="Quyền trong nhà, không phải role Account") MemberRole role,
        @Schema(description="Trạng thái membership") MemberStatus status,
        @Schema(description="Tham gia gần nhất, UTC") LocalDateTime joinedAt,
        @Schema(description="Thời điểm rời/bị loại",nullable=true) Instant endedAt) {
        public static MemberView of(HouseMember m) { return new MemberView(m.getHouseMemberId(),
            m.getAccount()==null?null:m.getAccount().getAccountId(),m.getDisplayName(),m.getRole(),m.getStatus(),m.getJoinedAt(),m.getEndedAt()); }
    }
    @Schema(name="HouseDetail")
    public record Detail(@Schema(description="Thông tin nhà") HouseView house,
        @Schema(description="Membership của người gọi") MemberView membership) {}
    @Schema(description="Trang kết quả, bắt đầu từ 0.")
    public record PageView<T>(@Schema(description="Danh sách kết quả") List<T> items,
        @Schema(description="Trang từ 0") int page, @Schema(description="Kích thước trang") int size,
        @Schema(description="Tổng số bản ghi") long totalElements, @Schema(description="Tổng số trang") int totalPages) {
        public static <T> PageView<T> of(Page<T> p) { return new PageView<>(p.getContent(),p.getNumber(),p.getSize(),p.getTotalElements(),p.getTotalPages()); }
    }
    @Schema(name="HouseInvitationRequest")
    public record InviteWrite(@Schema(description="Email được trim/lowercase",format="email",example="member@example.com")
        @NotBlank(message="Không được để trống.") @Email(message="Email không hợp lệ.") @Size(max=255,message="Không vượt quá 255 ký tự.") String email,
        @Schema(description="ID MEMBER đang hoạt động, chưa có Account; null để tham gia bình thường",nullable=true) @Positive(message="ID phải là số dương.") Long targetMemberId) {
        public InviteWrite { email=email==null?null:email.strip().toLowerCase(Locale.ROOT); }
    }
    @Schema(name="HouseInvitationView")
    public record InvitationView(@Schema(description="ID lời mời") Long invitationId,
        @Schema(description="ID nhà") Long houseId, @Schema(description="Tên nhà") String houseName,
        @Schema(description="Email nhận lời mời") String invitedEmail,
        @Schema(description="Hồ sơ có sẵn, nếu có") Long targetMemberId,
        @Schema(description="Trạng thái nghiệp vụ; không phải kết quả gửi SMTP") InvitationStatus status,
        @Schema(description="Kết quả gửi SMTP, không bảo đảm mail đã đến hộp thư") DeliveryStatus emailDeliveryStatus,
        @Schema(description="Hết hạn sau 7 ngày, UTC") Instant expiresAt,
        @Schema(description="Thời điểm chấp nhận",nullable=true) Instant acceptedAt,
        @Schema(description="Email người mời, nếu có",nullable=true) String invitedByEmail,
        @Schema(description="Tên người mời, nếu có",nullable=true) String inviterName) {
        public static InvitationView of(HouseInvitation i,Instant now) {
            String byEmail = i.getInvitedBy() != null && i.getInvitedBy().getAccount() != null ? i.getInvitedBy().getAccount().getEmail() : null;
            String byName = i.getInvitedBy() != null ? i.getInvitedBy().getDisplayName() : null;
            return new InvitationView(
            i.getInvitationId(),i.getHouse().getHouseId(),i.getHouse().getHouseName(),i.getInvitedEmail(),
            i.getTargetMember()==null?null:i.getTargetMember().getHouseMemberId(),
            i.getStatus()==InvitationStatus.PENDING&&!i.getExpiresAt().isAfter(now)?InvitationStatus.EXPIRED:i.getStatus(),
            i.getEmailDeliveryStatus(),i.getExpiresAt(),i.getAcceptedAt(),byEmail,byName); }
    }
    @Schema(name="InvitationAccepted")
    public record Accepted(@Schema(description="Lời mời đã sử dụng") InvitationView invitation,
        @Schema(description="Membership đã liên kết/tạo/khôi phục") MemberView membership) {}
    @Schema(name="AwayModeRequest")
    public record AwayWrite(@Schema(description="Lưu cấu hình bật/tắt; chưa gửi robot") @NotNull(message="Không được để trống.") Boolean enabled,
        @Schema(description="Giờ bắt đầu; cùng null với giờ kết thúc",example="22:00",nullable=true) LocalTime startTime,
        @Schema(description="Giờ kết thúc; hỗ trợ qua đêm",example="06:00",nullable=true) LocalTime endTime,
        @Schema(description="Tên múi giờ hợp lệ",example="Asia/Ho_Chi_Minh") @NotBlank(message="Không được để trống.") @Size(max=255,message="Không vượt quá 255 ký tự.") String timezone,
        @Schema(description="Theo dõi chuyển động") @NotNull(message="Không được để trống.") Boolean movementDetectionEnabled,
        @Schema(description="Theo dõi xâm nhập") @NotNull(message="Không được để trống.") Boolean intrusionDetectionEnabled,
        @Schema(description="Theo dõi cháy, chỉ là cấu hình") @NotNull(message="Không được để trống.") Boolean fireDetectionEnabled,
        @Schema(description="Cấu hình thông báo") @NotNull(message="Không được để trống.") Boolean notificationEnabled) {}
    @Schema(name="AwayModeView")
    public record AwayView(@Schema(description="ID cấu hình") Long awayModeId,
        @Schema(description="Cấu hình hiện hành") AwayWrite configuration) {
        public static AwayView of(AwayMode a) { return new AwayView(a.getAwayModeId(),new AwayWrite(
            a.getEnabled(),a.getStartTime(),a.getEndTime(),a.getTimezone(),a.getMovementDetectionEnabled(),
            a.getIntrusionDetectionEnabled(),a.getFireDetectionEnabled(),a.getNotificationEnabled())); }
    }
    @Schema(name="SensorThresholdRequest")
    public record ThresholdWrite(@Schema(description="Ngưỡng warning; không có mặc định") @NotNull(message="Không được để trống.") @Digits(integer=12,fraction=2,message="Tối đa 12 chữ số nguyên và 2 chữ số thập phân.") BigDecimal warningThreshold,
        @Schema(description="Critical phải lớn hơn warning") @NotNull(message="Không được để trống.") @Digits(integer=12,fraction=2,message="Tối đa 12 chữ số nguyên và 2 chữ số thập phân.") BigDecimal criticalThreshold,
        @Schema(description="Đơn vị đúng danh mục cảm biến") @NotBlank(message="Không được để trống.") @Size(max=64,message="Không vượt quá 64 ký tự.") String unit,
        @Schema(description="Bật/tắt cấu hình") @NotNull(message="Không được để trống.") Boolean enabled,
        @Schema(description="Độ chênh dưới ngưỡng cảnh báo để xác nhận hồi phục cho LPG_PPM hoặc AIR_QUALITY_PPM")
        @PositiveOrZero @Digits(integer=8,fraction=4) BigDecimal hysteresis) {
        public ThresholdWrite(BigDecimal warningThreshold, BigDecimal criticalThreshold, String unit, Boolean enabled) {
            this(warningThreshold, criticalThreshold, unit, enabled, null);
        }
    }
    @Schema(name="SensorThresholdView")
    public record ThresholdView(@Schema(description="ID cấu hình") Long thresholdId,
        @Schema(description="Chỉ số") String metricType, @Schema(description="Ngưỡng đã lưu") ThresholdWrite configuration) {
        public static ThresholdView of(SensorThreshold t) { return new ThresholdView(t.getThresholdId(),t.getMetric(),
            new ThresholdWrite(t.getWarningValue(),t.getCriticalValue(),t.getUnit(),t.getEnabled(),t.getHysteresisValue())); }
    }
}
