package com.hsmibot.media.api;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import com.hsmibot.common.api.ApiException;
import com.hsmibot.workflow.service.GatewayCredentials;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.concurrent.Semaphore;

/** Rejects excess Robot upload requests before Spring parses and spools their multipart bodies. */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 20)
public class MediaUploadAdmissionFilter extends OncePerRequestFilter {
    private final Semaphore permits;
    private final GatewayCredentials gateway;

    public MediaUploadAdmissionFilter(@Value("${app.media.max-concurrent-uploads:3}") int maxConcurrentUploads,
                                      GatewayCredentials gateway) {
        if (maxConcurrentUploads < 1) throw new IllegalArgumentException("Upload concurrency must be positive");
        permits = new Semaphore(maxConcurrentUploads, true);
        this.gateway = gateway;
    }

    @Override protected boolean shouldNotFilter(HttpServletRequest request) {
        String uri = request.getRequestURI();
        String context = request.getContextPath();
        if (context != null && !context.isEmpty()) {
            if (!uri.startsWith(context + "/")) return true;
            uri = uri.substring(context.length());
        }
        return !"POST".equalsIgnoreCase(request.getMethod())
                || !uri.matches("/api/gateway/robots/[^/]+/media/[^/]+/upload");
    }

    @Override protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        try {
            gateway.validateKey(request.getHeader("X-Robot-Gateway-Key"));
        } catch (ApiException e) {
            response.setStatus(e.status().value());
            response.setContentType("application/json"); response.setCharacterEncoding("UTF-8");
            response.getWriter().write("{\"code\":\"GATEWAY_UNAUTHORIZED\",\"message\":\"Robot Gateway credential không hợp lệ.\",\"fieldErrors\":{}}");
            return;
        }
        if (!permits.tryAcquire()) {
            response.setStatus(429);
            response.setContentType("application/json"); response.setCharacterEncoding("UTF-8");
            response.getWriter().write("{\"code\":\"UPLOAD_CONCURRENCY_LIMIT\",\"message\":\"Đang có quá nhiều upload đồng thời.\",\"fieldErrors\":{}}");
            return;
        }
        try { chain.doFilter(request, response); }
        finally { permits.release(); }
    }
}
