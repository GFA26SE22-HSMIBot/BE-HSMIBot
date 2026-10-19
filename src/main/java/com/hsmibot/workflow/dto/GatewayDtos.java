package com.hsmibot.workflow.dto;
import io.swagger.v3.oas.annotations.media.Schema; import jakarta.validation.constraints.*;
public final class GatewayDtos { private GatewayDtos(){}
 @Schema(name="RobotGatewayAck") public record Ack(@NotBlank @Size(max=160) @Schema(example="msg-robot-001") String messageId,
   @NotBlank @Pattern(regexp="DISPATCHED|RUNNING|SUCCEEDED|FAILED|CANCELED") @Schema(example="SUCCEEDED") String status,
   @Size(max=100000) String outputData, @Size(max=2000) String errorMessage) {}
 @Schema(name="RobotGatewayAckResponse") public record AckResponse(String messageId,Long stepRunId,String status,boolean duplicate) {}
}
