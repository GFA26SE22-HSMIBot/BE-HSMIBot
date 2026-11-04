package com.hsmibot.media;

import com.hsmibot.media.api.MediaUploadAdmissionFilter;
import com.hsmibot.workflow.service.GatewayCredentials;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

class MediaUploadAdmissionFilterTest {
    @Test void rejectsExcessRequestBeforeItReachesMultipartParsing() throws Exception {
        var filter = new MediaUploadAdmissionFilter(1, new GatewayCredentials("test-key"));
        var entered = new CountDownLatch(1); var release = new CountDownLatch(1);
        var firstRequest = request(); var firstResponse = new MockHttpServletResponse();
        var failure = new AtomicReference<Throwable>();
        Thread first = new Thread(() -> {
            try { filter.doFilter(firstRequest, firstResponse, (req, res) -> { entered.countDown(); try { release.await(3, TimeUnit.SECONDS); } catch (InterruptedException e) { Thread.currentThread().interrupt(); throw new jakarta.servlet.ServletException(e); } }); }
            catch (Throwable e) { failure.set(e); }
        });
        first.start();
        try {
            assertTrue(entered.await(2, TimeUnit.SECONDS));
            var secondResponse = new MockHttpServletResponse();
            filter.doFilter(request(), secondResponse, (req, res) -> fail("excess upload must be rejected before the chain"));
            assertEquals(429, secondResponse.getStatus());
            assertTrue(secondResponse.getContentAsString().contains("UPLOAD_CONCURRENCY_LIMIT"));
        } finally { release.countDown(); first.join(3000); }
        assertFalse(first.isAlive()); assertNull(failure.get()); assertEquals(200, firstResponse.getStatus());
    }

    @Test void rejectsUnauthenticatedRequestBeforeMultipartParsing() throws Exception {
        var filter = new MediaUploadAdmissionFilter(1, new GatewayCredentials("test-key"));
        var request = request();
        request.removeHeader("X-Robot-Gateway-Key");
        var response = new MockHttpServletResponse();
        filter.doFilter(request, response, (req, res) -> fail("unauthorized request must not reach multipart parsing"));
        assertEquals(401, response.getStatus());
        assertTrue(response.getContentAsString().contains("GATEWAY_UNAUTHORIZED"));
    }

    @Test void checksAuthenticationWhenApplicationHasContextPath() throws Exception {
        var filter=new MediaUploadAdmissionFilter(1,new GatewayCredentials("test-key"));
        var request=new MockHttpServletRequest("POST","/robot-app/api/gateway/robots/1/media/2/upload");
        request.setContextPath("/robot-app");
        var response=new MockHttpServletResponse();
        filter.doFilter(request,response,(req,res)->fail("context path must not bypass gateway authentication"));
        assertEquals(401,response.getStatus());
    }

    private MockHttpServletRequest request() {
        var request = new MockHttpServletRequest("POST", "/api/gateway/robots/1/media/2/upload");
        request.addHeader("X-Robot-Gateway-Key", "test-key");
        return request;
    }
}
