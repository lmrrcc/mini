package com.cherrytest.mini.okta.application;

import java.util.List;
import org.jspecify.annotations.Nullable;

public record IdentityClaims(
        String issuer,
        String subject,
        String audience,
        long expiresAt,
        long issuedAt,
        long authTime,
        @Nullable String nonce,
        List<String> methods,
        @Nullable String context,
        String email,
        boolean emailVerified) {
    public IdentityClaims {
        methods = List.copyOf(methods);
    }
}
