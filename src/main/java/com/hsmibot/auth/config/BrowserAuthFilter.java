package com.hsmibot.auth.config;

import com.hsmibot.common.api.ApiError;
import jakarta.servlet.*;
import jakarta.servlet.http.*;
import org.springframework.web.filter.OncePerRequestFilter;
import tools.jackson.databind.json.JsonMapper;
import java.io.IOException;
import java.util.Set;

/**
 * Cookie-authenticated auth endpoints require an explicitly trusted Origin.
 * Native clients use a custom header and cannot include browser Origin/cookies.
 */
public class BrowserAuthFilter extends OncePerRequestFilter {
    public static final Set<String> PUBLIC_PATHS = Set.of("/api/auth/register", "/api/auth/login",
        "/api/auth/refresh", "/api/auth/logout", "/api/auth/google", "/api/auth/email/otp/request", "/api/auth/email/verify",
                "/api/auth/email/password/request", "/api/auth/email/password/reset");
    private static final Set<String> PROTECTED_TRANSPORT_PATHS = Set.of("/api/accounts/me/identities/google");
    private final AuthProperties properties;
    private final JsonMapper json;
    public BrowserAuthFilter(AuthProperties properties, JsonMapper json) {
        this.properties = properties; this.json = json;
    }
    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        String path = request.getServletPath();
        if (path.isEmpty()) path = request.getRequestURI().substring(request.getContextPath().length());
        return !"POST".equals(request.getMethod()) || !(PUBLIC_PATHS.contains(path) || PROTECTED_TRANSPORT_PATHS.contains(path));
    }
    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
        throws ServletException, IOException {
        String client = request.getHeader("X-Client-Type");
        String origin = request.getHeader("Origin");
        boolean mobile = "mobile".equals(client);
        boolean invalidClient = client != null && !"web".equals(client) && !mobile;
        boolean invalidOrigin = mobile
            ? origin != null || request.getHeader("Cookie") != null || request.getCookies() != null
            : origin == null || !properties.allowedOrigins().contains(origin);
        if (invalidClient || invalidOrigin) {
            response.setStatus(invalidClient ? 400 : 403);
            response.setContentType("application/json;charset=UTF-8");
            response.getWriter().write(json.writeValueAsString(
                invalidClient
                    ? new ApiError("INVALID_CLIENT_TYPE", "Loại client phải là web hoặc mobile.")
                    : new ApiError("AUTH_CLIENT_REJECTED", "Nguồn yêu cầu không hợp lệ.")));
            return;
        }
        chain.doFilter(request, response);
    }
}
