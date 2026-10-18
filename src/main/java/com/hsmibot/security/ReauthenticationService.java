package com.hsmibot.security;
import com.hsmibot.account.repository.AccountRepository;
import com.hsmibot.auth.repository.AccountIdentityRepository;
import com.hsmibot.auth.service.*;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.*;
import java.time.*;
import java.util.*;
import java.security.SecureRandom;
import static com.hsmibot.house.service.HouseAccess.error;
@Service @Transactional
public class ReauthenticationService {
    @Schema(description="Xác thực lại bằng đúng một trong password hoặc Google ID token của identity đã liên kết")
    public record Request(@Size(max=256) @Schema(description="Mật khẩu hiện tại; tối đa 72 byte UTF-8",format="password",accessMode=Schema.AccessMode.WRITE_ONLY) String password,
        @Size(max=16384) @Schema(description="Google ID token của identity đã liên kết",accessMode=Schema.AccessMode.WRITE_ONLY) String googleIdToken) {}
    @Schema(description="Bằng chứng xác thực lại dùng một lần, hết hạn sau 5 phút; không phải access JWT")
    public record Proof(@Schema(description="Opaque proof gửi trong body thao tác nhạy cảm",example="<reauthentication-proof>") String proof,
        @Schema(description="Thời điểm hết hạn UTC",format="date-time") Instant expiresAt) {}
    private final SystemAccess access;private final AccountRepository accounts;private final AccountIdentityRepository identities;
    private final GoogleTokenVerifier google;private final PasswordEncoder passwords;private final ReauthenticationRepository proofs;private final Clock clock;private final RateLimitService limits;
    public ReauthenticationService(SystemAccess access,AccountRepository accounts,AccountIdentityRepository identities,GoogleTokenVerifier google,PasswordEncoder passwords,ReauthenticationRepository proofs,Clock clock,RateLimitService limits){
        this.access=access;this.accounts=accounts;this.identities=identities;this.google=google;this.passwords=passwords;this.proofs=proofs;this.clock=clock;this.limits=limits;}
    public Proof issue(Long id,Request b){
        limits.consume("reauth",String.valueOf(id),5,Duration.ofMinutes(15),"REAUTHENTICATION_RATE_LIMITED");
        var a=accounts.lockById(id).orElseThrow(()->error(401,"UNAUTHORIZED","Vui lòng đăng nhập lại."));access.eligible(id);
        if((b.password()==null)==(b.googleIdToken()==null))throw error(400,"INVALID_REQUEST","Cần đúng một phương thức xác thực lại.");
        boolean valid;
        if(b.password()!=null) valid=a.getPasswordHash()!=null && b.password().getBytes(java.nio.charset.StandardCharsets.UTF_8).length<=72 && passwords.matches(b.password(),a.getPasswordHash());
        else {var identity=google.verify(b.googleIdToken());valid=identities.findByAccountAccountIdAndProvider(id,"GOOGLE").filter(i->i.getProviderSubject().equals(identity.subject())).isPresent();}
        if(!valid)throw error(401,"REAUTHENTICATION_FAILED","Thông tin xác thực lại không hợp lệ.");
        byte[] bytes=new byte[32];new SecureRandom().nextBytes(bytes);String raw=Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        var p=new Reauthentication();p.setTokenHash(AuthService.hash(raw));p.setAccountId(id);p.setExpiresAt(clock.instant().plusSeconds(300));proofs.save(p);return new Proof(raw,p.getExpiresAt());
    }
    public void consume(Long id,String raw){
        if(raw==null || !raw.matches("[A-Za-z0-9_-]{43}"))throw error(403,"REAUTHENTICATION_REQUIRED","Cần xác thực lại.");
        var p=proofs.lock(AuthService.hash(raw)).orElseThrow(()->error(403,"REAUTHENTICATION_REQUIRED","Cần xác thực lại."));
        if(!p.getAccountId().equals(id)||p.getConsumedAt()!=null||!p.getExpiresAt().isAfter(clock.instant()))throw error(403,"REAUTHENTICATION_REQUIRED","Bằng chứng xác thực không hợp lệ hoặc đã hết hạn.");
        p.setConsumedAt(clock.instant());proofs.save(p);
    }
}
