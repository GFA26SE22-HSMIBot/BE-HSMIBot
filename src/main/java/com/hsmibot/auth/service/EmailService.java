package com.hsmibot.auth.service;

import com.hsmibot.auth.config.IdentityProperties;
import com.hsmibot.common.api.ApiException;
import org.springframework.http.HttpStatus;
import org.springframework.mail.*;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.stereotype.Service;

@Service
public class EmailService {
    private final JavaMailSender sender;
    private final IdentityProperties properties;
    public EmailService(JavaMailSender sender, IdentityProperties properties) {
        this.sender = sender; this.properties = properties;
    }
    public void sendOtp(String email, String otp) {
        if (properties.mailFrom() == null || properties.mailFrom().isBlank()) throw unavailable();
        var message = new SimpleMailMessage();
        message.setFrom(properties.mailFrom()); message.setTo(email);
        message.setSubject("HSMIBot - Xác minh email");
        message.setText("Mã xác minh email HSMIBot của bạn là: " + otp + "\nMã có hiệu lực "
            + properties.otpTtl().toMinutes() + " phút. Không chia sẻ mã với bất kỳ ai.");
        try { sender.send(message); }
        catch (MailException failure) { throw unavailable(); }
    }
    private static ApiException unavailable() {
        return new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "EMAIL_SERVICE_UNAVAILABLE",
            "Chưa thể gửi email. Tài khoản chưa xác minh vẫn được giữ; vui lòng yêu cầu gửi lại mã sau.");
    }
}
