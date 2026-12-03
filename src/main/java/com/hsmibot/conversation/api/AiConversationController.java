package com.hsmibot.conversation.api;

import com.hsmibot.common.api.ApiResponse;
import com.hsmibot.common.security.CurrentAccountResolver;
import com.hsmibot.conversation.service.AiConversationService;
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

    @GetMapping
    public ApiResponse<List<AiConversationDtos.Summary>> list(
            Principal principal,
            @RequestHeader(value = "X-Account-Id", required = false) Long accountHeader,
            @PathVariable Long houseId) {
        return ApiResponse.of(service.list(accounts.resolve(principal, accountHeader), houseId));
    }

    @GetMapping("/bootstrap")
    public ApiResponse<AiConversationDtos.Bootstrap> bootstrap(
            Principal principal,
            @RequestHeader(value = "X-Account-Id", required = false) Long accountHeader,
            @PathVariable Long houseId) {
        return ApiResponse.of(service.bootstrap(accounts.resolve(principal, accountHeader), houseId));
    }

    @PostMapping
    public ApiResponse<AiConversationDtos.Conversation> create(
            Principal principal,
            @RequestHeader(value = "X-Account-Id", required = false) Long accountHeader,
            @PathVariable Long houseId,
            @RequestBody(required = false) AiConversationDtos.CreateRequest request) {
        return ApiResponse.of(service.create(accounts.resolve(principal, accountHeader), houseId, request));
    }

    @GetMapping("/{conversationId}")
    public ApiResponse<AiConversationDtos.Conversation> get(
            Principal principal,
            @RequestHeader(value = "X-Account-Id", required = false) Long accountHeader,
            @PathVariable Long houseId,
            @PathVariable Long conversationId) {
        return ApiResponse.of(service.get(accounts.resolve(principal, accountHeader), houseId, conversationId));
    }

    @PostMapping("/{conversationId}/messages")
    public ApiResponse<AiConversationDtos.Conversation> append(
            Principal principal,
            @RequestHeader(value = "X-Account-Id", required = false) Long accountHeader,
            @PathVariable Long houseId,
            @PathVariable Long conversationId,
            @Valid @RequestBody AiConversationDtos.AppendMessageRequest request) {
        return ApiResponse.of(service.append(accounts.resolve(principal, accountHeader), houseId, conversationId, request));
    }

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
