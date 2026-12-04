package com.hsmibot.person;

import com.hsmibot.common.api.ApiResponse;
import com.hsmibot.workflow.service.GatewayCredentials;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirements;
import io.swagger.v3.oas.annotations.tags.Tag;
import io.swagger.v3.oas.annotations.media.*;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.time.Instant;

@RestController
@RequestMapping("/api/gateway/robots/{robotId}/person")
@Tag(name = "Person Detection Gateway")
@SecurityRequirements
public class PersonGatewayController {
    private final PersonConfigurationService service;
    private final GatewayCredentials credentials;
    private final PersonEventService events;

    public PersonGatewayController(PersonConfigurationService service, GatewayCredentials credentials,
            PersonEventService events) {
        this.service = service;
        this.credentials = credentials;
        this.events = events;
    }

    @GetMapping("/config")
    @Operation(summary = "Đồng bộ cấu hình giám sát người cho AI Service")
    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "200", content = @Content(mediaType = "application/json", schema = @Schema(implementation = com.hsmibot.common.api.ApiResponse.class), examples = @ExampleObject(value = "{\"data\":{\"robotId\":9,\"enabled\":false,\"version\":0}}")))
    public ApiResponse<PersonConfigurationService.View> config(@PathVariable Long robotId,
            @RequestHeader(value = "X-Robot-Gateway-Key", required = false) String key) {
        credentials.validateKey(key);
        return ApiResponse.of(service.gateway(robotId));
    }

    @PostMapping(value = "/events", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @Operation(summary = "Nhận sự kiện phát hiện người và ảnh bằng chứng")
    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "200", content = @Content(mediaType = "application/json", schema = @Schema(implementation = com.hsmibot.common.api.ApiResponse.class), examples = @ExampleObject(value = "{\"data\":{\"eventId\":1,\"alertId\":1,\"imageMediaId\":1,\"imageStatus\":\"AVAILABLE\"}}")))
    public ApiResponse<PersonEventService.Result> event(@PathVariable Long robotId,
            @RequestHeader(value = "X-Robot-Gateway-Key", required = false) String key,
            @RequestParam String eventKey, @RequestParam long configVersion,
            @RequestParam String source, @RequestParam double confidence,
            @RequestParam String bboxJson, @RequestParam Instant detectedAt,
            @RequestPart MultipartFile image) {
        credentials.validateKey(key);
        return ApiResponse.of(events.ingest(robotId, eventKey, configVersion, source,
                confidence, bboxJson, detectedAt, image));
    }

    public record StatusReport(long configVersion, String status, String source, Double inferenceMs) {}

    @PostMapping(value = "/events/{eventKey}/video", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @Operation(summary = "Gắn video bằng chứng cùng nguồn vào sự kiện người")
    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "200", content = @Content(mediaType = "application/json", schema = @Schema(implementation = com.hsmibot.common.api.ApiResponse.class), examples = @ExampleObject(value = "{\"data\":{\"videoMediaId\":2,\"uploadStatus\":\"AVAILABLE\"}}")))
    public ApiResponse<PersonEventService.VideoResult> video(@PathVariable Long robotId,
            @PathVariable String eventKey,
            @RequestHeader(value = "X-Robot-Gateway-Key", required = false) String key,
            @RequestParam long configVersion, @RequestPart MultipartFile video) {
        credentials.validateKey(key);
        return ApiResponse.of(events.ingestVideo(robotId, eventKey, configVersion, video));
    }

    @PostMapping("/status")
    @Operation(summary = "Nhận trạng thái hoạt động của Person Worker")
    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "200", content = @Content(mediaType = "application/json", schema = @Schema(implementation = com.hsmibot.common.api.ApiResponse.class), examples = @ExampleObject(value = "{\"data\":null}")))
    public ApiResponse<Void> report(@PathVariable Long robotId,
            @RequestHeader(value = "X-Robot-Gateway-Key", required = false) String key,
            @RequestBody StatusReport report) {
        credentials.validateKey(key);
        service.report(robotId, report.configVersion(), report.status(), report.source(), report.inferenceMs());
        return ApiResponse.of(null);
    }
}
