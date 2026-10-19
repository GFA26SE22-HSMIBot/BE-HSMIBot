package com.hsmibot.security;

import com.hsmibot.account.entity.*;
import com.hsmibot.account.repository.AccountRepository;
import com.hsmibot.auth.service.AuthService;
import org.springframework.stereotype.Component;
import static com.hsmibot.house.service.HouseAccess.error;

@Component
public class SystemAccess {
    private final AccountRepository accounts;
    public SystemAccess(AccountRepository accounts) { this.accounts = accounts; }
    public Account eligible(Long id) {
        var a = accounts.findById(id).orElseThrow(() -> error(401,"UNAUTHORIZED","Vui lòng đăng nhập lại."));
        AuthService.requireEligible(a); return a;
    }
    public Account admin(Long id) {
        var a = eligible(id);
        if (a.getSystemRole() != SystemRole.ADMIN) throw error(403,"SYSTEM_ADMIN_REQUIRED","Chỉ quản trị hệ thống được thực hiện thao tác này.");
        return a;
    }
    public Account user(Long id) {
        var a = eligible(id);
        if (a.getSystemRole() != SystemRole.USER) throw error(403,"ADMIN_HOUSE_ACCESS_DENIED","ADMIN không được tham gia hoặc truy cập House.");
        return a;
    }
}
