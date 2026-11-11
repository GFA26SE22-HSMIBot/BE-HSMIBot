package com.hsmibot.security;
import com.hsmibot.account.entity.*;
import com.hsmibot.account.repository.AccountRepository;
import com.hsmibot.auth.repository.RefreshTokenRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.data.domain.*;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.*;
import java.time.*;
import static com.hsmibot.house.service.HouseAccess.error;
@Service @Transactional
public class AdminService {
    @Schema(description="Thông tin tối thiểu cho quản trị; không có token/password hash hoặc dữ liệu House")
    public record AccountView(
        @Schema(description="ID tài khoản",example="1") Long accountId,
        @Schema(description="Email đăng nhập",example="user@example.com",format="email") String email,
        @Schema(description="Họ tên",example="Nguyễn An") String fullName,
        @Schema(description="Vai trò hệ thống, không phải role House") SystemRole systemRole,
        @Schema(description="Trạng thái vòng đời Account") AccountStatus status,
        @Schema(description="Email đã được xác minh",example="true") boolean emailVerified) {}
    @Schema(description="Lý do và xác thực lại cho thay đổi trạng thái tài khoản")
    public record Change(@NotBlank @Size(max=1000) @Schema(description="Lý do quản trị",example="Yêu cầu hỗ trợ đã được xác minh") String reason,
        @NotBlank @Size(max=128) @Schema(description="Proof xác thực lại",accessMode=Schema.AccessMode.WRITE_ONLY) String proof) {}
    @Schema(description="Cấu hình công khai cho vận hành; không chứa secret")
    public record Setting(@NotBlank @Size(max=1000) @Schema(description="Giá trị; maintenance.message tối đa 1000 ký tự",example="Hệ thống bảo trì lúc 23:00") String value,
        @Min(0) @Schema(description="Revision hiện tại, 0 khi chưa có",example="0") long revision) {}
    private final SystemAccess access;private final AccountRepository accounts;private final RefreshTokenRepository tokens;
    private final SecurityAudit audit;private final SecurityAuditRepository events;private final ReauthenticationService reauth;private final SystemSettingRepository settings;private final Clock clock;
    private final com.hsmibot.robot.service.TeleopService teleop;
    public AdminService(SystemAccess access,AccountRepository accounts,RefreshTokenRepository tokens,SecurityAudit audit,SecurityAuditRepository events,ReauthenticationService reauth,SystemSettingRepository settings,Clock clock,com.hsmibot.robot.service.TeleopService teleop){
        this.access=access;this.accounts=accounts;this.tokens=tokens;this.audit=audit;this.events=events;this.reauth=reauth;this.settings=settings;this.clock=clock;this.teleop=teleop;}
    public Page<AccountView> list(Long id,int page,int size){access.admin(id);return accounts.findAll(com.hsmibot.house.service.HouseAccess.page(page,size)).map(this::view);}
    public AccountView get(Long id,Long target){access.admin(id);return view(accounts.findById(target).orElseThrow(()->error(404,"ACCOUNT_NOT_FOUND","Không tìm thấy tài khoản.")));}
    public AccountView status(Long id,Long target,Change b,boolean active){
        // Serialize all administrator lifecycle actions before target locks; prevents disabling the last ADMIN concurrently.
        accounts.lockAdmins();access.admin(id);
        var a=accounts.lockById(target).orElseThrow(()->error(404,"ACCOUNT_NOT_FOUND","Không tìm thấy tài khoản."));
        if(!active && a.getSystemRole()==SystemRole.ADMIN && a.getStatus()==AccountStatus.ACTIVE && accounts.countBySystemRoleAndStatus(SystemRole.ADMIN,AccountStatus.ACTIVE)<=1)
            throw error(409,"LAST_ACTIVE_ADMIN","Không được vô hiệu hóa ADMIN hoạt động cuối cùng.");
        reauth.consume(id,b.proof());
        if(active){if(a.getStatus()!=AccountStatus.INACTIVE)throw error(409,"ACCOUNT_STATE_CONFLICT","Tài khoản chưa bị vô hiệu hóa.");a.reactivate();}else{a.deactivate();teleop.accessRevoked(target,null);}
        a.setUpdatedAt(LocalDateTime.ofInstant(clock.instant(),ZoneOffset.UTC));accounts.save(a);tokens.revokeAccount(target,clock.instant());
        audit.record(id,active?"ACCOUNT_REACTIVATED":"ACCOUNT_DEACTIVATED","ACCOUNT",target,b.reason());return view(a);
    }
    public Page<SecurityAuditEvent> audit(Long id,int page,int size){access.admin(id);if(page<0||size<1||size>100)throw error(400,"INVALID_REQUEST","page >= 0; size 1..100.");return events.findAll(PageRequest.of(page,size,Sort.by("occurredAt").descending()));}
    public Setting getSetting(Long id,String key){access.admin(id);key(key);var s=settings.findById(key).orElseThrow(()->error(404,"SETTING_NOT_FOUND","Chưa có cấu hình."));return new Setting(s.getValue(),s.getRevision());}
    public Setting setting(Long id,String key,Setting body){access.admin(id);key(key);var s=settings.findById(key).orElseGet(()->{var n=new SystemSetting();n.setKey(key);n.setValue("");return settings.saveAndFlush(n);});if(s.getRevision()!=body.revision())throw error(409,"SETTING_REVISION_CONFLICT","Cấu hình đã thay đổi.");s.setValue(body.value());settings.saveAndFlush(s);audit.record(id,"SYSTEM_SETTING_UPDATED","SYSTEM_SETTING",key,null);return new Setting(s.getValue(),s.getRevision());}
    private void key(String key){if(!"maintenance.message".equals(key))throw error(400,"SETTING_KEY_NOT_ALLOWED","Key chưa được hỗ trợ.");}
    private AccountView view(Account a){return new AccountView(a.getAccountId(),a.getEmail(),a.getFullName(),a.getSystemRole(),a.getStatus(),a.getEmailVerifiedAt()!=null);}
}
