package com.hsmibot.push.api;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.*;
public final class WebPushDtos { private WebPushDtos(){}
 @Schema(name="WebPushSubscriptionRequest",description="Thông tin subscription do trình duyệt cấp; private key không được gửi.")
 public record SubscriptionRequest(@NotBlank @Size(max=4000) @Schema(example="https://push.example.test/subscription/abc") String endpoint,@NotBlank @Size(max=512) String p256dh,@NotBlank @Size(max=512) String auth) {}
 @Schema(name="WebPushSubscriptionResponse") public record SubscriptionResponse(Long id,String endpoint,boolean enabled) {}
 @Schema(name="PushDeliveryResponse") public record DeliveryResponse(long queued) {}
}
