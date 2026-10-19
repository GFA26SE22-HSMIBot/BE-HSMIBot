package com.hsmibot.alert.api;
import io.swagger.v3.oas.annotations.media.Schema; import java.time.LocalDateTime;
@Schema(description="Kết quả phân phối Alert trong phạm vi một House.")
public record AlertDispatchResponse(@Schema(example="91") Long alertId,@Schema(example="10") Long houseId,@Schema(description="Số recipient ACTIVE trong House",example="3") int recipientCount,@Schema(description="Đã dedupe theo sự kiện/step",example="false") boolean deduplicated,@Schema(description="Bị chặn bởi cooldown",example="false") boolean cooldownSuppressed,@Schema(example="2026-10-19T12:05:00") LocalDateTime cooldownUntil) {}
