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
    public void sendResetCode(String email, String otp) {
        if (properties.mailFrom() == null || properties.mailFrom().isBlank()) return;
        var message = new SimpleMailMessage();
        message.setFrom(properties.mailFrom());
        message.setTo(email);
        message.setSubject("HSMIBot - Đặt lại mật khẩu");
        message.setText("Mã đặt lại mật khẩu của bạn là " + otp + ". Mã có hiệu lực "
            + properties.otpTtl().toMinutes() + " phút. Không chia sẻ mã với bất kỳ ai."
            + "\nNếu bạn không yêu cầu đổi mật khẩu, hãy bỏ qua email này.");
        try { sender.send(message); }
        catch (MailException failure) {
            // Keep the public response identical for registered and unknown addresses.
            org.slf4j.LoggerFactory.getLogger(EmailService.class).warn("Password recovery email delivery failed");
        }
    }
    private static ApiException unavailable() {
        return new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "EMAIL_SERVICE_UNAVAILABLE",
            "Chưa thể gửi email. Tài khoản chưa xác minh vẫn được giữ; vui lòng yêu cầu gửi lại mã sau.");
    }

    public void sendHouseInvitation(String email, Long invitationId, String houseName) {
        if (properties.mailFrom() == null || properties.mailFrom().isBlank())
            throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "EMAIL_SERVICE_UNAVAILABLE", "Chưa cấu hình email mời.");
        var message = new SimpleMailMessage();
        message.setFrom(properties.mailFrom()); message.setTo(email);
        message.setSubject("HSMIBot - Lời mời tham gia nhà");
        message.setText("Bạn được mời tham gia nhà: " + houseName
            + "\nVui lòng đăng nhập HSMIBot bằng email nhận thư để xem và chấp nhận lời mời số "
            + invitationId + ". Lời mời có hiệu lực 7 ngày kể từ lúc tạo.");
        try { sender.send(message); }
        catch (MailException failure) {
            throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "EMAIL_SERVICE_UNAVAILABLE",
                "Chưa thể gửi email mời. Lời mời trong ứng dụng vẫn được giữ.");
        }
    }
}
