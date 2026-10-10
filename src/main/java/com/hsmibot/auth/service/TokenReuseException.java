package com.hsmibot.auth.service;

import com.hsmibot.common.api.ApiException;
import org.springframework.http.HttpStatus;

public class TokenReuseException extends ApiException {
    public TokenReuseException() {
        super(HttpStatus.UNAUTHORIZED, "REFRESH_TOKEN_REUSED", "Phiên đăng nhập đã bị thu hồi. Vui lòng đăng nhập lại.");
    }
}
