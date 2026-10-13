package com.hsmibot.media.api;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;
import jakarta.validation.constraints.PositiveOrZero;
import io.swagger.v3.oas.annotations.media.Schema;

@Schema(description = "Metadata/reference media; không chứa bytes và không thực hiện upload.")
public record MediaRequest(@NotBlank String mediaType, @NotBlank String fileName,
                           @NotBlank String mimeType, @PositiveOrZero Long fileSize,
                           @Size(max = 2048) String filePath, @Size(max = 2048) String thumbnailPath,
                           @PositiveOrZero Integer duration, Long alertId, Long missionEventId) {}
