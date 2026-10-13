package com.cherrytest.mini.okta.domain;

import java.nio.charset.StandardCharsets;
import java.util.Set;
import org.jspecify.annotations.Nullable;

public record AuthorizeQuery(
        String clientId,
        String redirectUri,
        String responseType,
        @Nullable String state,
        @Nullable String scope,
        @Nullable String loginHint,
        @Nullable String autoApprove,
        @Nullable String nonce,
        @Nullable String codeChallenge,
        @Nullable String codeChallengeMethod) {
    private static final int MAXIMUM_CORRELATION_BYTES = 512;
    private static final Set<String> SUPPORTED_SCOPES = Set.of("openid", "profile", "email");

    public void validateFor(IdentityPolicy policy) {
        if (!responseType.equals("code")) {
            throw OktaError.invalidRequest("response_type must be code");
        }
        if (!clientId.equals(policy.clientId())) {
            throw OktaError.invalidClient();
        }
        policy.requireRedirectUri(redirectUri);
        Pkce.validateRequest(codeChallenge, codeChallengeMethod);
        if (invalidCorrelation(nonce) || invalidCorrelation(state)) {
            throw OktaError.invalidRequest("invalid nonce or state");
        }
        if (UnicodeWhitespace.split(scopeOrEmpty()).stream().anyMatch(item -> !SUPPORTED_SCOPES.contains(item))) {
            throw OktaError.invalidRequest("unsupported scope");
        }
    }

    public String scopeOrEmpty() {
        return scope == null ? "" : scope;
    }

    public boolean requestsAutoApproval() {
        return "1".equals(autoApprove);
    }

    private static boolean invalidCorrelation(@Nullable String value) {
        return value != null
                && (value.isEmpty() || value.getBytes(StandardCharsets.UTF_8).length > MAXIMUM_CORRELATION_BYTES);
    }
}
