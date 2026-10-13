package com.cherrytest.mini.okta.domain;

import java.time.Duration;
import java.util.List;
import org.jspecify.annotations.Nullable;

public record IdentityPolicy(
        String issuer,
        String audience,
        String clientId,
        String clientSecret,
        String allowedEmail,
        List<String> allowedRedirectUris,
        boolean cherryTestGrant,
        boolean autoApprove,
        @Nullable String interactivePassword,
        @Nullable String mfaTestCode,
        String mfaContext,
        Duration accessTtl,
        Duration refreshTtl) {
    public IdentityPolicy {
        allowedRedirectUris = List.copyOf(allowedRedirectUris);
    }

    public void requireClient(String candidateClientId, String candidateClientSecret) {
        if (!clientId.equals(candidateClientId) || !clientSecret.equals(candidateClientSecret)) {
            throw OktaError.invalidClient();
        }
    }

    public void requireRedirectUri(String redirectUri) {
        RedirectUri.validate(allowedRedirectUris, redirectUri);
    }

    public void requireAllowedEmail(String email) {
        if (!allowedEmail.equals(email)) {
            throw OktaError.invalidRequest("email not allowed");
        }
    }

    public boolean interactive() {
        return interactivePassword != null;
    }

    public boolean offersSecondFactor() {
        return mfaTestCode != null;
    }

    public boolean acceptsCredentials(@Nullable String email, @Nullable String password) {
        return allowedEmail.equals(email) && interactivePassword != null && interactivePassword.equals(password);
    }

    public boolean acceptsSecondFactor(String code) {
        return code.equals(mfaTestCode);
    }
}
