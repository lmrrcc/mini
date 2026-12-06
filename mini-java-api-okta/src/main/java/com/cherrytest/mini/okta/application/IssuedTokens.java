package com.cherrytest.mini.okta.application;

import org.jspecify.annotations.Nullable;

public record IssuedTokens(
        String accessToken,
        String tokenType,
        long expiresIn,
        String refreshToken,
        String scope,
        @Nullable String idToken) {
    IssuedTokens withScope(String grantedScope) {
        return new IssuedTokens(accessToken, tokenType, expiresIn, refreshToken, grantedScope, idToken);
    }

    IssuedTokens withIdToken(String identityToken) {
        return new IssuedTokens(accessToken, tokenType, expiresIn, refreshToken, scope, identityToken);
    }
}
