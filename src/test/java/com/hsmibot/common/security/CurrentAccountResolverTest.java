package com.hsmibot.common.security;

import org.junit.jupiter.api.Test;
import java.security.Principal;
import static org.junit.jupiter.api.Assertions.*;

class CurrentAccountResolverTest {
    @Test void headerIsRejectedUnlessExplicitlyEnabled() {
        var resolver = new CurrentAccountResolver(false);
        assertThrows(IllegalArgumentException.class, () -> resolver.resolve(null, 42L));
    }
    @Test void principalAlwaysWinsOverTheLocalTestHeader() {
        var resolver = new CurrentAccountResolver(true);
        Principal principal = () -> "7";
        assertEquals(7L, resolver.resolve(principal, 42L));
    }
    @Test void localHeaderCanBeUsedOnlyWhenEnabled() {
        var resolver = new CurrentAccountResolver(true);
        assertEquals(42L, resolver.resolve(null, 42L));
    }
}
