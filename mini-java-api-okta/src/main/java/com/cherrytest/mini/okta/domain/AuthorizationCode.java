package com.cherrytest.mini.okta.domain;

import java.util.List;
import org.jspecify.annotations.Nullable;

public record AuthorizationCode(
        String clientId,
        String redirectUri,
        String email,
        long expiresAt,
        @Nullable String nonce,
        @Nullable String codeChallenge,
        String scope,
        long authTime,
        List<String> methods,
        @Nullable String context) {
    public static final long LIFETIME_SECONDS = 300;

    public AuthorizationCode {
        methods = List.copyOf(methods);
    }

    public void redeem(String candidateClientId, String candidateRedirectUri, @Nullable String verifier, long now) {
        if (expiresAt <= now) {
            throw OktaError.invalidGrant();
        }
        if (!clientId.equals(candidateClientId) || !redirectUri.equals(candidateRedirectUri)) {
            throw OktaError.invalidGrant();
        }
        Pkce.verify(codeChallenge, verifier);
    }

    public boolean grantsIdentity() {
        return UnicodeWhitespace.split(scope).contains("openid");
    }
}
