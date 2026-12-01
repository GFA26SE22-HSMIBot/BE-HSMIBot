package com.hsmibot.auth.config;

import com.hsmibot.account.repository.AccountRepository;
import com.hsmibot.auth.service.AuthService;
import com.hsmibot.common.api.*;
import jakarta.servlet.*;
import jakarta.servlet.http.*;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.filter.OncePerRequestFilter;
import tools.jackson.databind.json.JsonMapper;
import java.io.IOException;

/** Reject legacy JWTs for unverified/suspended accounts, without trusting stale JWT claims. */
public class AccountEligibilityFilter extends OncePerRequestFilter {
    private final AccountRepository accounts;
    private final JsonMapper json;
    public AccountEligibilityFilter(AccountRepository accounts, JsonMapper json) { this.accounts = accounts; this.json = json; }
    @Override protected boolean shouldNotFilter(HttpServletRequest request) {
        String path = request.getServletPath();
        if (path.isEmpty()) path = request.getRequestURI().substring(request.getContextPath().length());
        return !path.startsWith("/api/") || ("POST".equals(request.getMethod()) && BrowserAuthFilter.PUBLIC_PATHS.contains(path));
    }
    @Override protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
        throws ServletException, IOException {
        var authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication != null && authentication.getPrincipal() instanceof Jwt jwt) {
            try {
                var account = accounts.findById(Long.valueOf(jwt.getSubject())).orElseThrow(() ->
                    new ApiException(org.springframework.http.HttpStatus.UNAUTHORIZED, "UNAUTHORIZED", "Vui lòng đăng nhập lại."));
                AuthService.requireEligible(account);
                String path = request.getRequestURI().substring(request.getContextPath().length());
                boolean adminPath = path.equals("/api/admin") || path.startsWith("/api/admin/");
                // Voice command analysis is read-only and explicitly supports System Administrator accounts.
                boolean voiceCommandAnalysis = "POST".equals(request.getMethod())
                    && path.matches("/api/houses/[0-9]+/voice-commands/?");
                boolean aiConversation = path.matches("/api/houses/[0-9]+/ai-conversations(?:/.*)?");
                boolean personal = path.equals("/api/accounts/me") || path.startsWith("/api/accounts/me/")
                    || path.equals("/api/auth/logout-all") || path.equals("/api/auth/reauthenticate");
                if(adminPath && account.getSystemRole()!=com.hsmibot.account.entity.SystemRole.ADMIN)
                    throw new ApiException(org.springframework.http.HttpStatus.FORBIDDEN,"SYSTEM_ADMIN_REQUIRED","Chỉ quản trị hệ thống được truy cập.");
                if(!adminPath && !personal && !voiceCommandAnalysis && !aiConversation
                    && account.getSystemRole()==com.hsmibot.account.entity.SystemRole.ADMIN)
                    throw new ApiException(org.springframework.http.HttpStatus.FORBIDDEN,"ADMIN_HOUSE_ACCESS_DENIED","ADMIN không được truy cập dữ liệu House.");
            } catch (ApiException failure) {
                response.setStatus(failure.status().value()); response.setContentType("application/json;charset=UTF-8");
                response.getWriter().write(json.writeValueAsString(new ApiError(failure.code(), failure.getMessage()))); return;
            }
        }
        chain.doFilter(request, response);
    }
}
