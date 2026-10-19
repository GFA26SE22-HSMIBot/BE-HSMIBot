package com.hsmibot.push.api;
import com.hsmibot.common.security.CurrentAccountResolver; import com.hsmibot.push.api.WebPushDtos.*; import com.hsmibot.push.service.WebPushService;
import io.swagger.v3.oas.annotations.*; import io.swagger.v3.oas.annotations.media.*; import io.swagger.v3.oas.annotations.responses.ApiResponse; import io.swagger.v3.oas.annotations.security.SecurityRequirement; import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid; import java.security.Principal; import org.springframework.web.bind.annotation.*;
@RestController @RequestMapping("/api/push") @Tag(name="Alert, Media & History",description="Web Push subscription và hàng đợi phân phối.") @SecurityRequirement(name="bearerAuth")
public class WebPushController { private final WebPushService service; private final CurrentAccountResolver accounts; public WebPushController(WebPushService s,CurrentAccountResolver a){service=s;accounts=a;}
 @Operation(operationId="upsertWebPushSubscription",summary="Đăng ký Web Push",description="Bearer JWT; tạo hoặc cập nhật subscription của Account hiện tại. Không lưu private key.") @ApiResponse(responseCode="200",description="Subscription đã lưu",content=@Content(mediaType="application/json",schema=@Schema(implementation=SubscriptionResponse.class),examples=@ExampleObject(value="{\"data\":{\"id\":1,\"enabled\":true}}")))
 @PutMapping("/subscriptions") public SubscriptionResponse upsert(Principal p,@RequestHeader(value="X-Account-Id",required=false)Long h,@Valid @RequestBody SubscriptionRequest req){return service.upsert(accounts.resolve(p,h),req);}
 @Operation(operationId="disableWebPushSubscription",summary="Tắt Web Push",description="Bearer JWT; vô hiệu hóa subscription thuộc Account hiện tại, không xóa lịch sử queue.") @ApiResponse(responseCode="204",description="Đã tắt")
 @DeleteMapping("/subscriptions") public void remove(Principal p,@RequestHeader(value="X-Account-Id",required=false)Long h,@RequestParam String endpoint){service.remove(accounts.resolve(p,h),endpoint);}
}
