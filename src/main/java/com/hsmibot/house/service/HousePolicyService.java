package com.hsmibot.house.service;

import com.hsmibot.house.entity.*;
import com.hsmibot.house.repository.HouseAccessPolicyRepository;
import com.hsmibot.house.repository.HouseMemberPermissionRepository;
import com.hsmibot.house.repository.HouseMemberRepository;
import com.hsmibot.robot.service.TeleopService;
import com.hsmibot.security.SecurityAudit;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.Min;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

import static com.hsmibot.house.service.HouseAccess.error;

@Service
@Transactional
public class HousePolicyService {
    public enum Permission {
        HISTORY,
        MEDIA,
        LIVE_VIEW,
        TELEOP,
        MISSION_RUN,
        ROBOT_COMMAND,
        WORKFLOW_MANAGE
    }

    @Schema(description = "Quyền mặc định cho mọi MEMBER mới trong House; mặc định tắt. OWNER cập nhật với revision hiện tại.")
    public record Policy(
            @Schema(description = "Cho MEMBER xem live stream", example = "false") boolean memberLiveViewEnabled,
            @Schema(description = "Cho MEMBER xem lịch sử và cảnh báo", example = "false") boolean memberHistoryEnabled,
            @Schema(description = "Cho MEMBER xem media", example = "false") boolean memberMediaEnabled,
            @Min(0) @Schema(description = "Phiên bản chống ghi đè đồng thời", example = "0") long revision) {
    }

    @Schema(name = "MemberPermissionUpdateRequest", description = "Cấu hình 7 quyền chức năng cho một thành viên cụ thể trong House.")
    public record MemberPermissionUpdate(
            @Schema(description = "Xem Camera trực tiếp", example = "true") boolean liveViewEnabled,
            @Schema(description = "Xem Cảnh báo & Nhật ký nhiệm vụ", example = "true") boolean historyEnabled,
            @Schema(description = "Xem & tải Ảnh/Video", example = "true") boolean mediaEnabled,
            @Schema(description = "Lái Robot thủ công (Teleop) & Dừng khẩn cấp", example = "false") boolean teleopEnabled,
            @Schema(description = "Tạo/Chạy/Hủy Nhiệm vụ & Gọi Robot tới điểm", example = "false") boolean missionRunEnabled,
            @Schema(description = "Ra lệnh cho Robot bằng giọng nói/văn bản & Trợ lý Robot", example = "false") boolean robotCommandEnabled,
            @Schema(description = "Tạo/Sửa/Kích hoạt Quy trình & Lịch trình tuần tra", example = "false") boolean workflowManageEnabled,
            @Min(0) @Schema(description = "Phiên bản chống ghi đè đồng thời", example = "0") long revision) {
    }

    @Schema(name = "MemberPermissionView", description = "Quyền hiệu lực theo từng thành viên trong House.")
    public record MemberPermissionView(
            @Schema(description = "ID membership trong nhà") Long houseMemberId,
            @Schema(description = "ID Account; null nếu chỉ là hồ sơ nhận diện", nullable = true) Long accountId,
            @Schema(description = "Tên hiển thị thành viên") String displayName,
            @Schema(description = "Email tài khoản nếu đã liên kết", nullable = true) String email,
            @Schema(description = "Vai trò trong nhà") MemberRole role,
            @Schema(description = "Thành viên đã liên kết tài khoản đăng nhập") boolean hasAccount,
            @Schema(description = "Đã có cấu hình riêng cho thành viên hay đang kế thừa mặc định") boolean customized,
            @Schema(description = "Xem Camera trực tiếp") boolean liveViewEnabled,
            @Schema(description = "Xem Cảnh báo & Nhật ký nhiệm vụ") boolean historyEnabled,
            @Schema(description = "Xem & tải Ảnh/Video") boolean mediaEnabled,
            @Schema(description = "Lái Robot thủ công (Teleop)") boolean teleopEnabled,
            @Schema(description = "Tạo/Chạy/Hủy Nhiệm vụ & Gọi Robot tới điểm") boolean missionRunEnabled,
            @Schema(description = "Ra lệnh cho Robot & Trợ lý Robot") boolean robotCommandEnabled,
            @Schema(description = "Quản lý Quy trình & Lịch trình") boolean workflowManageEnabled,
            @Schema(description = "Phiên bản revision") long revision,
            @Schema(description = "Thời điểm cập nhật gần nhất, UTC", nullable = true) Instant updatedAt) {
    }

    @Autowired
    private ObjectProvider<com.hsmibot.realtime.HouseRealtimePublisher> realtime;

    private void permissionsChanged(Long houseId) {
        if (realtime != null) realtime.ifAvailable(publisher ->
            publisher.memberEvent(houseId, "permissions.changed", java.util.Map.of()));
    }

    private final HouseAccess access;
    private final HouseAccessPolicyRepository policies;
    private final HouseMemberPermissionRepository memberPermissions;
    private final HouseMemberRepository members;
    private final SecurityAudit audit;
    private final ObjectProvider<TeleopService> teleopServiceProvider;

    public HousePolicyService(HouseAccess access, HouseAccessPolicyRepository policies, SecurityAudit audit) {
        this(access, policies, null, null, audit, null);
    }

    @Autowired
    public HousePolicyService(
            HouseAccess access,
            HouseAccessPolicyRepository policies,
            HouseMemberPermissionRepository memberPermissions,
            HouseMemberRepository members,
            SecurityAudit audit,
            ObjectProvider<TeleopService> teleopServiceProvider) {
        this.access = access;
        this.policies = policies;
        this.memberPermissions = memberPermissions;
        this.members = members;
        this.audit = audit;
        this.teleopServiceProvider = teleopServiceProvider;
    }

    @Transactional(readOnly = true)
    public Policy get(Long id, Long hid) {
        var member = access.member(id, hid);
        var housePolicy = policies.findById(hid).orElseGet(() -> empty(hid));
        if (member.getRole() == MemberRole.OWNER || memberPermissions == null) {
            return view(housePolicy);
        }
        var custom = memberPermissions.findById(member.getHouseMemberId()).orElse(null);
        if (custom == null) {
            return view(housePolicy);
        }
        return new Policy(custom.isLiveViewEnabled(), custom.isHistoryEnabled(), custom.isMediaEnabled(), housePolicy.getRevision());
    }

    public Policy update(Long id, Long hid, Policy b) {
        access.lock(hid);
        access.owner(id, hid);
        var p = policies.findById(hid).orElseGet(() -> policies.saveAndFlush(empty(hid)));
        if (p.getRevision() != b.revision()) {
            throw error(409, "POLICY_REVISION_CONFLICT", "Chính sách đã thay đổi; vui lòng tải lại.");
        }
        p.setMemberLiveViewEnabled(b.memberLiveViewEnabled());
        p.setMemberHistoryEnabled(b.memberHistoryEnabled());
        p.setMemberMediaEnabled(b.memberMediaEnabled());
        policies.saveAndFlush(p);
        permissionsChanged(hid);
        audit.record(id, "HOUSE_POLICY_UPDATED", "HOUSE", hid, null);
        return view(p);
    }

    @Transactional(readOnly = true)
    public List<MemberPermissionView> listMemberPermissions(Long accountId, Long houseId) {
        access.owner(accountId, houseId);
        if (members == null || memberPermissions == null) {
            throw new IllegalStateException("Per-member permissions repository is not configured");
        }
        var housePolicy = policies.findById(houseId).orElseGet(() -> empty(houseId));
        Map<Long, HouseMemberPermission> byMemberId = memberPermissions.findByHouseId(houseId).stream()
                .collect(Collectors.toMap(HouseMemberPermission::getHouseMemberId, Function.identity(), (a, b) -> a));
        return members.findByHouseHouseIdAndStatus(houseId, MemberStatus.ACTIVE, Pageable.unpaged()).getContent().stream()
                .sorted(Comparator
                        .comparing((HouseMember m) -> m.getRole() == MemberRole.OWNER ? 0 : 1)
                        .thenComparing(HouseMember::getHouseMemberId))
                .map(m -> toMemberView(m, byMemberId.get(m.getHouseMemberId()), housePolicy))
                .toList();
    }

    @Transactional(readOnly = true)
    public MemberPermissionView getMyPermissions(Long accountId, Long houseId) {
        var member = access.member(accountId, houseId);
        var housePolicy = policies.findById(houseId).orElseGet(() -> empty(houseId));
        HouseMemberPermission custom = memberPermissions == null
                ? null
                : memberPermissions.findById(member.getHouseMemberId()).orElse(null);
        return toMemberView(member, custom, housePolicy);
    }

    public MemberPermissionView updateMemberPermissions(
            Long accountId,
            Long houseId,
            Long houseMemberId,
            MemberPermissionUpdate body) {
        access.lock(houseId);
        access.owner(accountId, houseId);
        if (members == null || memberPermissions == null) {
            throw new IllegalStateException("Per-member permissions repository is not configured");
        }
        HouseMember target = members.findByHouseHouseIdAndHouseMemberId(houseId, houseMemberId)
                .filter(m -> m.getStatus() == MemberStatus.ACTIVE)
                .orElseThrow(() -> error(404, "HOUSE_MEMBER_NOT_FOUND", "Không tìm thấy thành viên đang hoạt động trong nhà."));
        if (target.getRole() == MemberRole.OWNER) {
            throw error(409, "CANNOT_MODIFY_OWNER_PERMISSIONS", "Chủ nhà luôn có toàn quyền; không thể chỉnh sửa.");
        }

        HouseMemberPermission perm = memberPermissions.findByHouseIdAndHouseMemberId(houseId, houseMemberId)
                .orElseGet(() -> {
                    if (body.revision() != 0L) {
                        throw error(409, "POLICY_REVISION_CONFLICT", "Phân quyền thành viên đã thay đổi; vui lòng tải lại.");
                    }
                    var created = new HouseMemberPermission();
                    created.setHouseMemberId(houseMemberId);
                    created.setHouseId(houseId);
                    return memberPermissions.saveAndFlush(created);
                });
        if (perm.getRevision() != body.revision()) {
            throw error(409, "POLICY_REVISION_CONFLICT", "Phân quyền thành viên đã thay đổi; vui lòng tải lại.");
        }

        perm.setLiveViewEnabled(body.liveViewEnabled());
        perm.setHistoryEnabled(body.historyEnabled());
        perm.setMediaEnabled(body.mediaEnabled());
        perm.setTeleopEnabled(body.teleopEnabled());
        perm.setMissionRunEnabled(body.missionRunEnabled());
        perm.setRobotCommandEnabled(body.robotCommandEnabled());
        perm.setWorkflowManageEnabled(body.workflowManageEnabled());
        perm.setUpdatedAt(Instant.now());
        perm.setUpdatedByAccountId(accountId);
        perm = memberPermissions.saveAndFlush(perm);

        permissionsChanged(houseId);
        audit.record(accountId, "MEMBER_PERMISSION_UPDATED", "HOUSE_MEMBER", houseMemberId, null);
        if (teleopServiceProvider != null && target.getAccount() != null) {
            Long targetAccountId = target.getAccount().getAccountId();
            teleopServiceProvider.ifAvailable(teleop -> teleop.accessRevoked(targetAccountId, houseId));
        }

        var housePolicy = policies.findById(houseId).orElseGet(() -> empty(houseId));
        return toMemberView(target, perm, housePolicy);
    }

    @Transactional(readOnly = true)
    public boolean hasPermission(Long id, Long hid, Permission permission) {
        var member = access.member(id, hid);
        return hasPermission(member, permission);
    }

    @Transactional(readOnly = true)
    public void require(Long id, Long hid, Permission permission) {
        var member = access.member(id, hid);
        if (!hasPermission(member, permission)) {
            throw error(403, "HOUSE_POLICY_DENIED", "Chính sách House không cho phép thao tác này.");
        }
    }

    private boolean hasPermission(HouseMember member, Permission permission) {
        if (member.getRole() == MemberRole.OWNER) {
            return true;
        }
        Long houseId = member.getHouse().getHouseId();
        HouseMemberPermission custom = memberPermissions == null
                ? null
                : memberPermissions.findById(member.getHouseMemberId()).orElse(null);
        if (custom != null) {
            return switch (permission) {
                case LIVE_VIEW -> custom.isLiveViewEnabled();
                case HISTORY -> custom.isHistoryEnabled();
                case MEDIA -> custom.isMediaEnabled();
                case TELEOP -> custom.isTeleopEnabled();
                case MISSION_RUN -> custom.isMissionRunEnabled();
                case ROBOT_COMMAND -> custom.isRobotCommandEnabled();
                case WORKFLOW_MANAGE -> custom.isWorkflowManageEnabled();
            };
        }
        var housePolicy = policies.findById(houseId).orElseGet(() -> empty(houseId));
        return switch (permission) {
            case HISTORY -> housePolicy.isMemberHistoryEnabled();
            case MEDIA -> housePolicy.isMemberMediaEnabled();
            case LIVE_VIEW -> housePolicy.isMemberLiveViewEnabled();
            case TELEOP, MISSION_RUN, ROBOT_COMMAND, WORKFLOW_MANAGE -> false;
        };
    }

    private MemberPermissionView toMemberView(
            HouseMember member,
            HouseMemberPermission custom,
            HouseAccessPolicy housePolicy) {
        boolean isOwner = member.getRole() == MemberRole.OWNER;
        boolean hasAccount = member.getAccount() != null;
        String email = hasAccount ? member.getAccount().getEmail() : null;
        Long accountId = hasAccount ? member.getAccount().getAccountId() : null;
        if (isOwner) {
            return new MemberPermissionView(
                    member.getHouseMemberId(),
                    accountId,
                    member.getDisplayName(),
                    email,
                    member.getRole(),
                    hasAccount,
                    true,
                    true, true, true, true, true, true, true,
                    0L,
                    null);
        }
        if (custom != null) {
            return new MemberPermissionView(
                    member.getHouseMemberId(),
                    accountId,
                    member.getDisplayName(),
                    email,
                    member.getRole(),
                    hasAccount,
                    true,
                    custom.isLiveViewEnabled(),
                    custom.isHistoryEnabled(),
                    custom.isMediaEnabled(),
                    custom.isTeleopEnabled(),
                    custom.isMissionRunEnabled(),
                    custom.isRobotCommandEnabled(),
                    custom.isWorkflowManageEnabled(),
                    custom.getRevision(),
                    custom.getUpdatedAt());
        }
        return new MemberPermissionView(
                member.getHouseMemberId(),
                accountId,
                member.getDisplayName(),
                email,
                member.getRole(),
                hasAccount,
                false,
                housePolicy.isMemberLiveViewEnabled(),
                housePolicy.isMemberHistoryEnabled(),
                housePolicy.isMemberMediaEnabled(),
                false, false, false, false,
                0L,
                null);
    }

    private HouseAccessPolicy empty(Long hid) {
        var p = new HouseAccessPolicy();
        p.setHouseId(hid);
        return p;
    }

    private Policy view(HouseAccessPolicy p) {
        return new Policy(p.isMemberLiveViewEnabled(), p.isMemberHistoryEnabled(), p.isMemberMediaEnabled(), p.getRevision());
    }
}
