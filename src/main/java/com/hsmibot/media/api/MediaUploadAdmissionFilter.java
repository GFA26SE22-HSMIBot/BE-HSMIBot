package com.hsmibot.media.api;

import com.hsmibot.common.api.ApiException;
import com.hsmibot.media.service.MediaUploadAdmission;
import com.hsmibot.media.service.MediaUploadReadiness;
import com.hsmibot.workflow.service.GatewayCredentials;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.concurrent.Semaphore;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Authenticates, reserves upload capacity, and commits RECEIVING before multipart parsing. */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 20)
public class MediaUploadAdmissionFilter extends OncePerRequestFilter {
    public static final String ATTEMPT_ATTRIBUTE = MediaUploadAdmissionFilter.class.getName() + ".attempt";
    private static final Logger log = LoggerFactory.getLogger(MediaUploadAdmissionFilter.class);
    private static final Pattern UPLOAD_PATH = Pattern.compile("/api/gateway/robots/([0-9]+)/media/([0-9]+)/upload");
    private final Semaphore permits;
    private final GatewayCredentials gateway;
    private final MediaUploadAdmission admission;
    private final MediaUploadReadiness readiness;

    public MediaUploadAdmissionFilter(@Value("${app.media.max-concurrent-uploads:3}") int maxConcurrentUploads,
                                      GatewayCredentials gateway, MediaUploadAdmission admission,
                                      MediaUploadReadiness readiness) {
        if (maxConcurrentUploads < 1) throw new IllegalArgumentException("Upload concurrency must be positive");
        permits = new Semaphore(maxConcurrentUploads, true);
        this.gateway = gateway;
        this.admission = admission;
        this.readiness = readiness;
    }

    @Override protected boolean shouldNotFilter(HttpServletRequest request) {
        return uploadPath(request) == null || !"POST".equalsIgnoreCase(request.getMethod());
    }

    @Override protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        try {
            gateway.validateKey(request.getHeader("X-Robot-Gateway-Key"));
        } catch (ApiException e) {
            writeError(response, e);
            return;
        }
        if (!readiness.isReady()) {
            writeError(response, HttpStatus.SERVICE_UNAVAILABLE, "MEDIA_UPLOAD_RECOVERY_PENDING",
                    "Media storage is not ready.");
            return;
        }
        if (!permits.tryAcquire()) {
            writeError(response, HttpStatus.TOO_MANY_REQUESTS, "UPLOAD_CONCURRENCY_LIMIT",
                    "Đang có quá nhiều upload đồng thời.");
            return;
        }
        MediaUploadAdmission.Attempt attempt = null;
        try {
            Matcher path = uploadPath(request);
            if (path == null) return;
            long robotId = Long.parseLong(path.group(1));
            long mediaId = Long.parseLong(path.group(2));
            if (robotId <= 0 || mediaId <= 0) {
                writeError(response, HttpStatus.BAD_REQUEST, "INVALID_REQUEST", "ID media hoặc robot không hợp lệ.");
                return;
            }
            attempt = admission.admit(robotId, mediaId);
            request.setAttribute(ATTEMPT_ATTRIBUTE, attempt);
            chain.doFilter(request, response);
        } catch (ApiException e) {
            writeError(response, e);
        } catch (NumberFormatException e) {
            writeError(response, HttpStatus.BAD_REQUEST, "INVALID_REQUEST", "ID media hoặc robot không hợp lệ.");
        } finally {
            if (attempt != null) {
                try {
                    admission.finishRequest(attempt);
                } catch (IOException | RuntimeException e) {
                    log.error("Could not finish Media upload admission for operation {}", attempt.operationId(), e);
                }
            }
            permits.release();
        }
    }

    private static Matcher uploadPath(HttpServletRequest request) {
        String uri=request.getRequestURI();
        String context=request.getContextPath();
        if(context!=null && !context.isEmpty()) {
            if(!uri.startsWith(context+"/"))return null;
            uri=uri.substring(context.length());
        }
        Matcher matcher=UPLOAD_PATH.matcher(uri);
        return matcher.matches()?matcher:null;
    }

    private static void writeError(HttpServletResponse response, ApiException error) throws IOException {
        writeError(response,error.status(),error.code(),error.getMessage());
    }

    private static void writeError(HttpServletResponse response,HttpStatus status,String code,String message) throws IOException {
        response.setStatus(status.value());
        response.setContentType("application/json");
        response.setCharacterEncoding("UTF-8");
        response.getWriter().write("{\"code\":\""+json(code)+"\",\"message\":\""+json(message)+"\",\"fieldErrors\":{}}");
    }

    private static String json(String value) {
        return value.replace("\\","\\\\").replace("\"","\\\"").replace("\r","\\r")
                .replace("\n","\\n").replace("\t","\\t");
    }
}
