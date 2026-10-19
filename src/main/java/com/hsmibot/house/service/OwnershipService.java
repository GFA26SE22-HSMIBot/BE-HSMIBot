package com.hsmibot.house.service;
import com.hsmibot.house.entity.*;
import com.hsmibot.house.repository.*;
import com.hsmibot.account.entity.SystemRole;
import com.hsmibot.account.repository.AccountRepository;
import com.hsmibot.security.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.*;
import java.time.*;
import java.util.*;
import static com.hsmibot.house.service.HouseAccess.error;
@Service @Transactional
public class OwnershipService {
    @Schema(description="Chuyển quyền cho MEMBER ACTIVE có Account USER đã xác minh")
    public record Create(@NotNull @Positive @Schema(description="HouseMember nhận quyền",example="12") Long targetMemberId,
        @NotBlank @Size(max=128) @Schema(description="Proof xác thực lại dùng một lần",accessMode=Schema.AccessMode.WRITE_ONLY) String proof) {}
    @Schema(description="Khôi phục quyền sở hữu; ADMIN khởi tạo, ADMIN khác phê duyệt, người nhận xác nhận")
    public record Recovery(@NotNull @Positive @Schema(description="House cần khôi phục",example="1") Long houseId,
        @NotNull @Positive @Schema(description="MEMBER nhận quyền",example="12") Long targetMemberId,
        @NotBlank @Size(max=1000) @Schema(description="Lý do đã được xác minh",example="Chủ sở hữu mất khả năng quản lý") String reason,
        @NotBlank @Size(max=255) @Schema(description="Mã tham chiếu bằng chứng; không gửi dữ liệu riêng tư",example="SUPPORT-2026-001") String evidenceReference,
        @NotBlank @Size(max=128) @Schema(description="Proof xác thực lại",accessMode=Schema.AccessMode.WRITE_ONLY) String proof) {}
    @Schema(description="Xác nhận thao tác nhạy cảm")
    public record Confirm(@NotBlank @Size(max=128) @Schema(description="Proof xác thực lại",accessMode=Schema.AccessMode.WRITE_ONLY) String proof) {}
    @Schema(description="Trạng thái chuyển/khôi phục quyền; thời gian UTC")
    public record View(
        @Schema(description="UUID yêu cầu",format="uuid") UUID requestId,
        @Schema(description="House cần chuyển/khôi phục quyền",example="1") Long houseId,
        @Schema(description="HouseMember nhận quyền",example="12") Long targetMemberId,
        @Schema(description="Loại yêu cầu",allowableValues={"TRANSFER","RECOVERY"}) String kind,
        @Schema(description="Trạng thái; PENDING quá thời hạn được xem là hết hạn khi thao tác",allowableValues={"PENDING","ACCEPTED","CANCELLED","EXPIRED"}) String status,
        @Schema(description="Hết hạn UTC sau 24 giờ",format="date-time") Instant expiresAt,
        @Schema(description="Thời điểm xử lý UTC; null nếu chưa xử lý",format="date-time",nullable=true) Instant resolvedAt) {}
    @jakarta.persistence.PersistenceContext private jakarta.persistence.EntityManager em;
    private final HouseAccess access;private final SystemAccess system;private final HouseRepository houses;private final HouseMemberRepository members;
    private final AccountRepository accounts;private final OwnershipRequestRepository requests;private final ReauthenticationService reauth;private final SecurityAudit audit;private final Clock clock;
    public OwnershipService(HouseAccess access,SystemAccess system,HouseRepository houses,HouseMemberRepository members,AccountRepository accounts,OwnershipRequestRepository requests,ReauthenticationService reauth,SecurityAudit audit,Clock clock){
        this.access=access;this.system=system;this.houses=houses;this.members=members;this.accounts=accounts;this.requests=requests;this.reauth=reauth;this.audit=audit;this.clock=clock;}
    public View create(Long id,Long hid,Create b){
        var h=access.lock(hid);access.owner(id,hid);target(hid,b.targetMemberId());reauth.consume(id,b.proof());
        return view(start(id,h,b.targetMemberId(),"TRANSFER",null,null));
    }
    public View recover(Long id,Recovery b){
        system.admin(id);var h=access.lock(b.houseId());target(b.houseId(),b.targetMemberId());reauth.consume(id,b.proof());
        return view(start(id,h,b.targetMemberId(),"RECOVERY",b.reason(),b.evidenceReference()));
    }
    private OwnershipRequest start(Long actor,House h,Long target,String kind,String reason,String evidence){
        for(var r:requests.findByHouseIdAndStatus(h.getHouseId(),"PENDING")){
            if(r.getExpiresAt().isAfter(clock.instant()))throw error(409,"OWNERSHIP_TRANSFER_CONFLICT","House đã có yêu cầu đang chờ.");
            r.setStatus("EXPIRED");r.setResolvedAt(clock.instant());requests.saveAndFlush(r);
        }
        var r=new OwnershipRequest();r.setRequestId(UUID.randomUUID());r.setHouseId(h.getHouseId());r.setFromAccountId(h.getOwnerAccount().getAccountId());
        r.setTargetMemberId(target);r.setKind(kind);r.setStatus("PENDING");r.setInitiatedByAccountId(actor);r.setReason(reason);r.setEvidenceReference(evidence);
        r.setCreatedAt(clock.instant());r.setExpiresAt(clock.instant().plusSeconds(86400));requests.saveAndFlush(r);
        audit.record(actor,"OWNERSHIP_"+kind+"_REQUESTED","HOUSE",h.getHouseId(),reason);return r;
    }
    public View get(Long id,Long hid,UUID rid){
        access.member(id,hid);var r=request(hid,rid);var m=access.target(hid,r.getTargetMemberId());
        if(!id.equals(r.getFromAccountId()) && (m.getAccount()==null||!id.equals(m.getAccount().getAccountId())))throw error(403,"HOUSE_ACCESS_DENIED","Chỉ các bên liên quan được xem yêu cầu.");return view(r);
    }
    public View approve(Long id,UUID rid,Confirm b){
        system.admin(id);var r=lookup(rid);access.lock(r.getHouseId());r=request(r.getHouseId(),rid);pending(r);
        if(!"RECOVERY".equals(r.getKind())||id.equals(r.getInitiatedByAccountId()))throw error(403,"INDEPENDENT_APPROVAL_REQUIRED","Cần ADMIN khác phê duyệt khôi phục.");
        reauth.consume(id,b.proof());r.setApprovedByAccountId(id);audit.record(id,"OWNERSHIP_RECOVERY_APPROVED","HOUSE",r.getHouseId(),r.getReason());return view(requests.save(r));
    }
    public View accept(Long id,Long hid,UUID rid,Confirm b,String kind){
        var h=access.lock(hid);var r=request(hid,rid);var recipient=access.target(hid,r.getTargetMemberId());system.user(id);
        if(!kind.equals(r.getKind())||recipient.getAccount()==null||!id.equals(recipient.getAccount().getAccountId()))throw error(403,"HOUSE_ACCESS_DENIED","Yêu cầu không dành cho tài khoản này.");
        if("ACCEPTED".equals(r.getStatus()))return view(r);
        pending(r);target(hid,r.getTargetMemberId());
        if(!h.getOwnerAccount().getAccountId().equals(r.getFromAccountId()))throw error(409,"OWNERSHIP_TRANSFER_CONFLICT","Chủ sở hữu đã thay đổi.");
        if("RECOVERY".equals(kind)&&r.getApprovedByAccountId()==null)throw error(409,"RECOVERY_APPROVAL_REQUIRED","Khôi phục chưa được phê duyệt.");
        // Lock both Accounts in ascending order; House is always locked before Accounts in ownership operations.
        for(Long aid:new TreeSet<>(List.of(r.getFromAccountId(),id))){var locked=accounts.lockById(aid).orElseThrow();em.refresh(locked);}
        if("TRANSFER".equals(kind))system.user(r.getFromAccountId());
        system.user(id);reauth.consume(id,b.proof());
        var old=members.findByHouseHouseIdAndAccountAccountId(hid,r.getFromAccountId()).orElseThrow();
        old.setRole(MemberRole.MEMBER);old.setUpdatedAt(now());members.saveAndFlush(old);
        recipient.setRole(MemberRole.OWNER);recipient.setUpdatedAt(now());members.saveAndFlush(recipient);
        h.setOwnerAccount(recipient.getAccount());h.setUpdatedAt(now());houses.save(h);
        r.setStatus("ACCEPTED");r.setResolvedAt(clock.instant());requests.save(r);
        audit.record(id,"OWNERSHIP_"+kind+"_ACCEPTED","HOUSE",hid,r.getReason());return view(r);
    }
    public View cancel(Long id,Long hid,UUID rid){
        access.lock(hid);access.owner(id,hid);var r=request(hid,rid);
        if(!"TRANSFER".equals(r.getKind())||!id.equals(r.getFromAccountId()))throw error(403,"HOUSE_ACCESS_DENIED","Không được hủy yêu cầu này.");return cancelRequest(id,r);
    }
    public View cancelRecovery(Long id,UUID rid){system.admin(id);var r=lookup(rid);access.lock(r.getHouseId());r=request(r.getHouseId(),rid);if(!"RECOVERY".equals(r.getKind()))throw error(404,"OWNERSHIP_REQUEST_NOT_FOUND","Không tìm thấy hồ sơ khôi phục.");return cancelRequest(id,r);}
    private View cancelRequest(Long id,OwnershipRequest r){pending(r);r.setStatus("CANCELLED");r.setResolvedAt(clock.instant());audit.record(id,"OWNERSHIP_REQUEST_CANCELLED","HOUSE",r.getHouseId(),null);return view(requests.save(r));}
    private HouseMember target(Long hid,Long mid){var m=access.target(hid,mid);if(m.getStatus()!=MemberStatus.ACTIVE||m.getRole()!=MemberRole.MEMBER||m.getAccount()==null)throw error(409,"TARGET_NOT_ELIGIBLE","Người nhận phải là MEMBER ACTIVE có Account.");system.user(m.getAccount().getAccountId());return m;}
    private OwnershipRequest lookup(UUID id){return requests.findById(id).orElseThrow(()->error(404,"OWNERSHIP_REQUEST_NOT_FOUND","Không tìm thấy yêu cầu."));}
    private OwnershipRequest request(Long hid,UUID id){var r=lookup(id);em.refresh(r);if(!hid.equals(r.getHouseId()))throw error(404,"OWNERSHIP_REQUEST_NOT_FOUND","Không tìm thấy yêu cầu.");return r;}
    private void pending(OwnershipRequest r){if(!"PENDING".equals(r.getStatus()))throw error(409,"OWNERSHIP_TRANSFER_CONFLICT","Yêu cầu không còn chờ xử lý.");if(!r.getExpiresAt().isAfter(clock.instant()))throw error(410,"OWNERSHIP_TRANSFER_EXPIRED","Yêu cầu đã hết hạn.");}
    private LocalDateTime now(){return LocalDateTime.ofInstant(clock.instant(),ZoneOffset.UTC);}
    private View view(OwnershipRequest r){return new View(r.getRequestId(),r.getHouseId(),r.getTargetMemberId(),r.getKind(),r.getStatus(),r.getExpiresAt(),r.getResolvedAt());}
}
