package com.hsmibot.account.controller;

import com.hsmibot.auth.service.AuthService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.Duration;

@RestController
@Tag(name = "Accounts", description = "Phục vụ ảnh đại diện đã tải lên của tài khoản.")
@RequestMapping("/api/accounts/avatars")
public class AccountAvatarController {
    private final AuthService service;

    public AccountAvatarController(AuthService service) {
        this.service = service;
    }

    @Operation(operationId = "getAccountAvatar", summary = "Tải ảnh đại diện của tài khoản")
    @ApiResponses({
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "200", description = "Ảnh đại diện"),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "404", description = "Không tìm thấy ảnh đại diện")
    })
    @GetMapping(value = "/{fileKey}", produces = {MediaType.IMAGE_JPEG_VALUE, MediaType.IMAGE_PNG_VALUE})
    public ResponseEntity<byte[]> getAvatar(
            @Parameter(description = "Khóa tệp ảnh đại diện", example = "account-1-550e8400-e29b-41d4-a716-446655440000.jpg")
            @PathVariable String fileKey) {
        var avatar = service.readAvatar(fileKey);
        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType(avatar.contentType()))
                .cacheControl(CacheControl.maxAge(Duration.ofDays(365)).cachePublic().immutable())
                .header("X-Content-Type-Options", "nosniff")
                .body(avatar.bytes());
    }
}
