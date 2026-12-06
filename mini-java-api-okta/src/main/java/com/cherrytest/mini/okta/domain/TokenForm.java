package com.cherrytest.mini.okta.domain;

import org.jspecify.annotations.Nullable;

public record TokenForm(
        String grantType,
        @Nullable String clientId,
        @Nullable String clientSecret,
        @Nullable String code,
        @Nullable String redirectUri,
        @Nullable String refreshToken,
        @Nullable String email,
        @Nullable String codeVerifier) {
    public String authenticate(IdentityPolicy policy) {
        String candidateClientId = clientId;
        String candidateClientSecret = clientSecret;
        if (candidateClientId == null || candidateClientSecret == null) {
            throw OktaError.invalidClient();
        }
        policy.requireClient(candidateClientId, candidateClientSecret);
        return candidateClientId;
    }
}
