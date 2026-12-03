package com.hsmibot.conversation.api;

import com.hsmibot.common.api.ApiResponse;
import com.hsmibot.common.security.CurrentAccountResolver;
import com.hsmibot.conversation.service.AiConversationService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.ExampleObject;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.security.Principal;
import java.util.List;

@RestController
@RequestMapping("/api/houses/{houseId}/ai-conversations")
@SecurityRequirement(name = "bearerAuth")
@Tag(name = "AI Conversations", description = "Lưu lịch sử hội thoại AI theo tài khoản và House.")
public class AiConversationController {
    private final AiConversationService service;
    private final CurrentAccountResolver accounts;

    public AiConversationController(AiConversationService service, CurrentAccountResolver accounts) {
        this.service = service;
        this.accounts = accounts;
    }

    @Operation(operationId = "listAiConversations", summary = "Liệt kê hội thoại AI trong nhà")
    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "200", description = "Danh sách hội thoại", content = @Content(mediaType = "application/json", schema = @Schema(implementation = ApiResponse.class), examples = @ExampleObject(value = "{\"data\":[]}")))
    @GetMapping
    public ApiResponse<List<AiConversationDtos.Summary>> list(
            Principal principal,
            @RequestHeader(value = "X-Account-Id", required = false) Long accountHeader,
            @PathVariable Long houseId) {
        return ApiResponse.of(service.list(accounts.resolve(principal, accountHeader), houseId));
    }

    @Operation(operationId = "bootstrapAiConversations", summary = "Tải dữ liệu ban đầu cho hội thoại AI")
    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "200", description = "Dữ liệu ban đầu", content = @Content(mediaType = "application/json", schema = @Schema(implementation = ApiResponse.class), examples = @ExampleObject(value = "{\"data\":{\"conversations\":[]}}")))
    @GetMapping("/bootstrap")
    public ApiResponse<AiConversationDtos.Bootstrap> bootstrap(
            Principal principal,
            @RequestHeader(value = "X-Account-Id", required = false) Long accountHeader,
            @PathVariable Long houseId) {
        return ApiResponse.of(service.bootstrap(accounts.resolve(principal, accountHeader), houseId));
    }

    @Operation(operationId = "createAiConversation", summary = "Tạo hội thoại AI")
    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "200", description = "Hội thoại mới", content = @Content(mediaType = "application/json", schema = @Schema(implementation = ApiResponse.class), examples = @ExampleObject(value = "{\"data\":{\"id\":1}}")))
    @PostMapping
    public ApiResponse<AiConversationDtos.Conversation> create(
            Principal principal,
            @RequestHeader(value = "X-Account-Id", required = false) Long accountHeader,
            @PathVariable Long houseId,
            @RequestBody(required = false) AiConversationDtos.CreateRequest request) {
        return ApiResponse.of(service.create(accounts.resolve(principal, accountHeader), houseId, request));
    }

    @Operation(operationId = "getAiConversation", summary = "Xem hội thoại AI")
    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "200", description = "Chi tiết hội thoại", content = @Content(mediaType = "application/json", schema = @Schema(implementation = ApiResponse.class), examples = @ExampleObject(value = "{\"data\":{\"id\":1,\"messages\":[]}}")))
    @GetMapping("/{conversationId}")
    public ApiResponse<AiConversationDtos.Conversation> get(
            Principal principal,
            @RequestHeader(value = "X-Account-Id", required = false) Long accountHeader,
            @PathVariable Long houseId,
            @PathVariable Long conversationId) {
        return ApiResponse.of(service.get(accounts.resolve(principal, accountHeader), houseId, conversationId));
    }

    @Operation(operationId = "appendAiConversationMessage", summary = "Thêm tin nhắn vào hội thoại AI")
    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "200", description = "Hội thoại đã cập nhật", content = @Content(mediaType = "application/json", schema = @Schema(implementation = ApiResponse.class), examples = @ExampleObject(value = "{\"data\":{\"id\":1,\"messages\":[]}}")))
    @PostMapping("/{conversationId}/messages")
    public ApiResponse<AiConversationDtos.Conversation> append(
            Principal principal,
            @RequestHeader(value = "X-Account-Id", required = false) Long accountHeader,
            @PathVariable Long houseId,
            @PathVariable Long conversationId,
            @Valid @RequestBody AiConversationDtos.AppendMessageRequest request) {
        return ApiResponse.of(service.append(accounts.resolve(principal, accountHeader), houseId, conversationId, request));
    }

    @Operation(operationId = "deleteAiConversation", summary = "Xóa hội thoại AI")
    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "200", description = "Đã xóa hội thoại", content = @Content(mediaType = "application/json", schema = @Schema(implementation = ApiResponse.class), examples = @ExampleObject(value = "{\"data\":null}")))
    @DeleteMapping("/{conversationId}")
    public ApiResponse<Void> delete(
            Principal principal,
            @RequestHeader(value = "X-Account-Id", required = false) Long accountHeader,
            @PathVariable Long houseId,
            @PathVariable Long conversationId) {
        service.delete(accounts.resolve(principal, accountHeader), houseId, conversationId);
        return ApiResponse.of(null);
    }
}
