package com.hsmibot.security;
import com.hsmibot.account.entity.*;
import com.hsmibot.account.repository.AccountRepository;
import com.hsmibot.auth.repository.RefreshTokenRepository;
import org.springframework.boot.*;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.env.Environment;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import java.nio.file.*;
import java.time.*;
import java.util.*;
/** Dedicated CLI, never a startup runner or public API. All input comes from the operator environment. */
public final class AdminTool {
    public static void main(String[] args){
        var app=new SpringApplication(com.hsmibot.HsmibotApplication.class);app.setWebApplicationType(WebApplicationType.NONE);
        app.addInitializers(context->context.getEnvironment().getPropertySources().addFirst(
            new org.springframework.core.env.MapPropertySource("adminToolSafety",Map.of(
                "spring.flyway.enabled",false,"spring.jpa.hibernate.ddl-auto","validate",
                "app.face.cleanup-enabled",false,"app.mapping.cleanup-enabled",false))));
        try(var ctx=app.run(args)){run(ctx);}
    }
    static void run(ConfigurableApplicationContext ctx){
        Environment env=ctx.getEnvironment();String action=required(env,"HSMIBOT_ADMIN_ACTION");
        String email=required(env,"HSMIBOT_ADMIN_EMAIL").strip().toLowerCase(Locale.ROOT);
        String reason=required(env,"HSMIBOT_ADMIN_REASON");if(reason.length()>1000)throw new IllegalArgumentException("Reason exceeds 1000 characters");
        if(!email.matches("[^\\s@]+@[^\\s@]+\\.[^\\s@]+")||email.length()>255)throw new IllegalArgumentException("Invalid admin email");
        var accounts=ctx.getBean(AccountRepository.class);var audit=ctx.getBean(SecurityAudit.class);var clock=ctx.getBean(Clock.class);
        new TransactionTemplate(ctx.getBean(PlatformTransactionManager.class)).executeWithoutResult(tx->{
            accounts.lockAdmins();var existing=accounts.lockByEmail(email);
            if("bootstrap".equals(action)){
                if(existing.isPresent()){if(existing.get().getSystemRole()!=SystemRole.ADMIN)throw new IllegalStateException("Existing USER cannot be promoted by bootstrap");return;}
                if(!"true".equals(required(env,"HSMIBOT_ADMIN_EMAIL_VERIFIED")))throw new IllegalArgumentException("Operator must verify admin email ownership");
                String password=secret(env);int length=password.codePointCount(0,password.length());
                if(length<12||password.getBytes(java.nio.charset.StandardCharsets.UTF_8).length>72)throw new IllegalArgumentException("Admin password requires >=12 code points and <=72 UTF-8 bytes");
                var a=new Account();a.setEmail(email);a.setFullName("System Administrator");a.setSystemRole(SystemRole.ADMIN);a.setStatus(AccountStatus.ACTIVE);a.setEmailVerifiedAt(clock.instant());
                a.setPasswordHash(ctx.getBean(PasswordEncoder.class).encode(password));a.setCreatedAt(LocalDateTime.ofInstant(clock.instant(),ZoneOffset.UTC));a.setUpdatedAt(a.getCreatedAt());accounts.saveAndFlush(a);
                audit.record(null,"ADMIN_BOOTSTRAPPED","ACCOUNT",a.getAccountId(),reason);return;
            }
            if(!Set.of("grant","revoke").contains(action))throw new IllegalArgumentException("Action must be bootstrap/grant/revoke");
            Long actor=Long.valueOf(required(env,"HSMIBOT_ADMIN_ACTOR_ID"));ctx.getBean(SystemAccess.class).admin(actor);
            var a=existing.orElseThrow(()->new IllegalStateException("Account not found"));
            if("grant".equals(action)){
                com.hsmibot.auth.service.AuthService.requireEligible(a);
                if(ctx.getBean(com.hsmibot.house.repository.HouseMemberRepository.class).existsByAccountAccountId(a.getAccountId()) || ctx.getBean(com.hsmibot.house.repository.HouseRepository.class).existsByOwnerAccountAccountId(a.getAccountId()))throw new IllegalStateException("Account has House membership/ownership");
                a.setSystemRole(SystemRole.ADMIN);
            }else{
                if(a.getSystemRole()!=SystemRole.ADMIN)throw new IllegalStateException("Account is not ADMIN");
                if(a.getStatus()==AccountStatus.ACTIVE&&accounts.countBySystemRoleAndStatus(SystemRole.ADMIN,AccountStatus.ACTIVE)<=1)throw new IllegalStateException("Cannot revoke last active ADMIN");a.setSystemRole(SystemRole.USER);
            }
            a.setUpdatedAt(LocalDateTime.ofInstant(clock.instant(),ZoneOffset.UTC));accounts.saveAndFlush(a);ctx.getBean(RefreshTokenRepository.class).revokeAccount(a.getAccountId(),clock.instant());
            audit.record(actor,"ADMIN_"+action.toUpperCase(Locale.ROOT),"ACCOUNT",a.getAccountId(),reason);
        });
    }
    private static String required(Environment env,String key){String v=env.getProperty(key);if(v==null||v.isBlank())throw new IllegalArgumentException("Missing "+key);return v;}
    private static String secret(Environment env){String file=env.getProperty("HSMIBOT_ADMIN_PASSWORD_FILE");if(file==null)return required(env,"HSMIBOT_ADMIN_PASSWORD");try{String value=Files.readString(Path.of(file));if(value.endsWith("\n")){value=value.substring(0,value.length()-1);if(value.endsWith("\r"))value=value.substring(0,value.length()-1);}return value;}catch(java.io.IOException e){throw new IllegalArgumentException("Cannot read admin secret file");}}
}
