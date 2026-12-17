package com.hsmibot.house.service;

import com.hsmibot.account.entity.Account;
import com.hsmibot.account.repository.AccountRepository;
import com.hsmibot.auth.service.AuthService;
import com.hsmibot.common.api.ApiException;
import com.hsmibot.house.entity.*;
import com.hsmibot.house.repository.*;
import org.springframework.stereotype.Component;
import org.springframework.http.HttpStatus;
import org.springframework.data.domain.*;
import org.springframework.transaction.annotation.Transactional;

/** Call within a transaction. Serialize house mutations before checking membership. */
@Component
public class HouseAccess {
    private final HouseRepository houses;
    private final HouseMemberRepository members;
    private final AccountRepository accounts;
    public HouseAccess(HouseRepository houses, HouseMemberRepository members, AccountRepository accounts) {
        this.houses=houses; this.members=members; this.accounts=accounts;
    }
    @Transactional(readOnly = true)
    public Account account(Long id) {
        var a=accounts.findById(id).orElseThrow(() -> error(401,"UNAUTHORIZED","Vui lòng đăng nhập lại."));
        AuthService.requireEligible(a);
        if(a.getSystemRole()!=com.hsmibot.account.entity.SystemRole.USER)
            throw error(403,"ADMIN_HOUSE_ACCESS_DENIED","ADMIN không được tham gia hoặc truy cập House.");
        return a;
    }
    public House lockForRead(Long id) {
        if (id == null || id <= 0) throw error(400,"INVALID_REQUEST","ID phải là số dương.");
        return houses.lockForRead(id).orElseThrow(() -> error(404,"HOUSE_NOT_FOUND","Không tìm thấy nhà."));
    }
    public House lock(Long id) {
        if(id==null || id<=0) throw error(400,"INVALID_REQUEST","ID phải là số dương.");
        return houses.lock(id).orElseThrow(() -> error(404,"HOUSE_NOT_FOUND","Không tìm thấy nhà."));
    }
    @Transactional(readOnly = true)
    public HouseMember member(Long accountId, Long houseId) {
        account(accountId);
        var m=members.findByHouseHouseIdAndAccountAccountId(houseId,accountId)
            .filter(v -> v.getStatus()==MemberStatus.ACTIVE)
            .orElseThrow(() -> error(403,"HOUSE_ACCESS_DENIED","Bạn không có quyền truy cập nhà này."));
        if(!"ACTIVE".equals(m.getHouse().getStatus())) throw error(403,"HOUSE_ACCESS_DENIED","Nhà không hoạt động.");
        return m;
    }
    @Transactional(readOnly = true)
    public HouseMember owner(Long accountId, Long houseId) {
        var m=member(accountId,houseId);
        if(m.getRole()!=MemberRole.OWNER || !m.getHouse().getOwnerAccount().getAccountId().equals(accountId))
            throw error(403,"HOUSE_OWNER_REQUIRED","Chỉ chủ sở hữu được thực hiện thao tác này.");
        return m;
    }
    @Transactional(readOnly = true)
    public HouseMember target(Long houseId, Long memberId) {
        if(memberId==null || memberId<=0) throw error(400,"INVALID_REQUEST","ID phải là số dương.");
        return members.findByHouseHouseIdAndHouseMemberId(houseId,memberId)
            .orElseThrow(() -> error(404,"HOUSE_MEMBER_NOT_FOUND","Không tìm thấy thành viên trong nhà."));
    }
    @Transactional(readOnly = true)
    public HouseMember face(Long accountId,Long houseId,Long memberId) {
        var caller=member(accountId,houseId); var target=target(houseId,memberId);
        if(caller.getRole()!=MemberRole.OWNER && !caller.getHouseMemberId().equals(memberId))
            throw error(403,"FACE_PROFILE_ACCESS_DENIED","Bạn chỉ được quản lý hồ sơ khuôn mặt của mình.");
        return caller;
    }
    public static Pageable page(int page,int size) {
        if(page<0 || size<1 || size>100) throw error(400,"INVALID_REQUEST","page >= 0, size từ 1 đến 100.");
        return PageRequest.of(page,size,Sort.by("createdAt").descending());
    }
    public static ApiException error(int status,String code,String message) {
        return new ApiException(HttpStatus.valueOf(status),code,message);
    }
}
