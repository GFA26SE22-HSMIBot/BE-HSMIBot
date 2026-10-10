package com.hsmibot.common.security;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import java.security.Principal;

/** Resolves identity from the authenticated principal. The header is deliberately opt-in for local tests only. */
@Component
public class CurrentAccountResolver {
    private final boolean headerEnabled;
    public CurrentAccountResolver(@Value("${app.auth.allow-account-header:false}") boolean headerEnabled) { this.headerEnabled = headerEnabled; }
    public Long resolve(Principal principal, Long header) {
        if (principal != null) {
            try { return Long.valueOf(principal.getName()); }
            catch (NumberFormatException e) { throw new IllegalArgumentException("Authenticated principal has no numeric account id"); }
        }
        if (headerEnabled && header != null) return header;
        throw new IllegalArgumentException("Authenticated account is required");
    }
}
