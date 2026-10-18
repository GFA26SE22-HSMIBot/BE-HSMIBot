package com.hsmibot.house.service;
import com.hsmibot.house.entity.*;
import com.hsmibot.house.repository.HouseAccessPolicyRepository;
import com.hsmibot.security.SecurityAudit;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.*;
import static com.hsmibot.house.service.HouseAccess.error;
@Service @Transactional
public class HousePolicyService {
    public enum Permission { HISTORY, MEDIA, LIVE_VIEW }
    @Schema(description="Quyền chung cho mọi MEMBER trong House; mặc định tắt. OWNER cập nhật với revision hiện tại.")
    public record Policy(@Schema(description="Cho MEMBER xem live stream",example="false") boolean memberLiveViewEnabled,
        @Schema(description="Cho MEMBER xem lịch sử và cảnh báo",example="false") boolean memberHistoryEnabled,
        @Schema(description="Cho MEMBER xem media",example="false") boolean memberMediaEnabled,
        @Min(0) @Schema(description="Phiên bản chống ghi đè đồng thời",example="0") long revision) {}
    private final HouseAccess access;private final HouseAccessPolicyRepository policies;private final SecurityAudit audit;
    public HousePolicyService(HouseAccess access,HouseAccessPolicyRepository policies,SecurityAudit audit){this.access=access;this.policies=policies;this.audit=audit;}
    public Policy get(Long id,Long hid){access.member(id,hid);return view(policies.findById(hid).orElseGet(()->empty(hid)));}
    public Policy update(Long id,Long hid,Policy b){
        access.lock(hid);access.owner(id,hid);var p=policies.findById(hid).orElseGet(()->policies.saveAndFlush(empty(hid)));
        if(p.getRevision()!=b.revision())throw error(409,"POLICY_REVISION_CONFLICT","Chính sách đã thay đổi; vui lòng tải lại.");
        p.setMemberLiveViewEnabled(b.memberLiveViewEnabled());p.setMemberHistoryEnabled(b.memberHistoryEnabled());p.setMemberMediaEnabled(b.memberMediaEnabled());
        policies.saveAndFlush(p);audit.record(id,"HOUSE_POLICY_UPDATED","HOUSE",hid,null);return view(p);
    }
    @Transactional(readOnly=true)
    public void require(Long id,Long hid,Permission permission){
        var m=access.member(id,hid);if(m.getRole()==MemberRole.OWNER)return;
        var p=policies.findById(hid).orElseGet(()->empty(hid));
        boolean allowed=switch(permission){case HISTORY->p.isMemberHistoryEnabled();case MEDIA->p.isMemberMediaEnabled();case LIVE_VIEW->p.isMemberLiveViewEnabled();};
        if(!allowed)throw error(403,"HOUSE_POLICY_DENIED","Chính sách House không cho phép thao tác này.");
    }
    private HouseAccessPolicy empty(Long hid){var p=new HouseAccessPolicy();p.setHouseId(hid);return p;}
    private Policy view(HouseAccessPolicy p){return new Policy(p.isMemberLiveViewEnabled(),p.isMemberHistoryEnabled(),p.isMemberMediaEnabled(),p.getRevision());}
}
