package com.hsmibot.workflow.dto;
import java.time.LocalDateTime;
public record GatewayCommandDtos(Long commandId,Long stepRunId,Long robotId,String action,String payload,String commandKey,LocalDateTime expiresAt,int attempts) {}
