package com.hsmibot.auth.service;

import com.hsmibot.auth.config.IdentityProperties;
import com.hsmibot.common.api.ApiException;
import org.junit.jupiter.api.Test;
import org.springframework.mail.*;
import org.springframework.mail.javamail.JavaMailSender;
import java.time.Duration;
import java.util.List;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.any;

class EmailServiceTest {
    @Test void smtpFailureHasSanitizedServiceError() {
        var sender = mock(JavaMailSender.class);
        doThrow(new MailSendException("Sensitive SMTP diagnostic")).when(sender).send(any(SimpleMailMessage.class));
        var service = new EmailService(sender, new IdentityProperties(List.of(), "", Duration.ofMinutes(10), Duration.ofSeconds(60), "sender@example.com"));
        assertThatThrownBy(() -> service.sendOtp("user@example.com", "012345"))
            .isInstanceOfSatisfying(ApiException.class, error -> {
                assertThat(error.code()).isEqualTo("EMAIL_SERVICE_UNAVAILABLE");
                assertThat(error.getMessage()).doesNotContain("Sensitive", "012345");
            });
    }
}
