package com.hsmibot.alert.api;

import io.swagger.v3.oas.annotations.media.Schema;

@Schema(description="Kết quả phân phối Alert trong phạm vi một House.")
public record AlertDispatchResponse(@Schema(example="91") Long alertId,
                                    @Schema(example="10") Long houseId,
                                    @Schema(description="Số HouseMember ACTIVE có Account được tạo recipient", example="3") int recipientCount) {}
