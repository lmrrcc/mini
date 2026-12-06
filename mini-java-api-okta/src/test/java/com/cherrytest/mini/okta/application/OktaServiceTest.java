package com.cherrytest.mini.okta.application;

import static com.cherrytest.mini.okta.OktaFixtures.CHALLENGE;
import static com.cherrytest.mini.okta.OktaFixtures.START;
import static com.cherrytest.mini.okta.OktaFixtures.VERIFIER;
import static com.cherrytest.mini.okta.OktaFixtures.as;
import static com.cherrytest.mini.okta.OktaFixtures.assertKind;
import static org.assertj.core.api.Assertions.assertThat;

import com.cherrytest.mini.okta.OktaFixtures;
import com.cherrytest.mini.okta.domain.AuthorizationCode;
import com.cherrytest.mini.okta.domain.AuthorizeQuery;
import com.cherrytest.mini.okta.domain.IdentityPolicy;
import com.cherrytest.mini.okta.domain.OktaError;
import com.cherrytest.mini.okta.domain.TokenForm;
import com.cherrytest.mini.okta.infrastructure.OktaSettings;
import com.nimbusds.jose.JOSEException;
import java.text.ParseException;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

class OktaServiceTest {
    private final OktaFixtures.MutableClock clock = new OktaFixtures.MutableClock(START);
    private final OktaSettings settings = OktaFixtures.settings(Map.of());
    private final IdentityPolicy policy = settings.policy();
    private final OktaService service = OktaFixtures.service(settings, clock);

    @Test
    void cherry_test_grant_issues_token_when_enabled() {
        IssuedTokens body = service.token(cherryTestForm(policy.clientSecret(), policy.allowedEmail()));
        assertThat(body.accessToken()).isNotEmpty();
        assertThat(body.refreshToken()).isNotEmpty();
        assertThat(body.expiresIn()).isEqualTo(3600);
    }

    @Test
    void oidc_id_token_binds_nonce_issuer_client_subject_and_authentication_time()
            throws ParseException, JOSEException {
        TokenForm form = oidcCode("browser-nonce");
        IssuedTokens tokens = service.token(form);
        Map<String, Object> claims = OktaFixtures.verifiedClaims(settings, tokens.idToken());
        assertThat(claims)
                .containsEntry("aud", policy.clientId())
                .containsEntry("iss", policy.issuer())
                .containsEntry("nonce", "browser-nonce")
                .containsEntry("sub", "user:" + policy.allowedEmail())
                .containsEntry("amr", List.of("pwd"));
        long authTime = as(claims.get("auth_time"), Long.class);
        long issuedAt = as(claims.get("iat"), Long.class);
        assertThat(authTime).isLessThanOrEqualTo(issuedAt);
        assertThat(issuedAt).isLessThan(as(claims.get("exp"), Long.class));
        assertKind(() -> service.token(form), OktaError.Kind.INVALID_GRANT);
    }

    @Test
    void wrong_verifier_consumes_code_and_cannot_be_replayed() {
        TokenForm form = oidcCode("nonce");
        assertKind(() -> service.token(withVerifier(form, "x".repeat(43))), OktaError.Kind.INVALID_GRANT);
        assertKind(() -> service.token(withVerifier(form, VERIFIER)), OktaError.Kind.INVALID_GRANT);
    }

    @Test
    void codes_expire_at_their_deadline() {
        TokenForm form = oidcCode("nonce");
        clock.advance(Duration.ofSeconds(AuthorizationCode.LIFETIME_SECONDS));
        assertKind(() -> service.token(form), OktaError.Kind.INVALID_GRANT);
    }

    @Test
    void code_is_bound_to_the_exact_redirect_uri() {
        TokenForm form = oidcCode("nonce");
        TokenForm moved = new TokenForm(
                form.grantType(),
                form.clientId(),
                form.clientSecret(),
                form.code(),
                policy.allowedRedirectUris().get(1),
                null,
                null,
                form.codeVerifier());
        assertKind(() -> service.token(moved), OktaError.Kind.INVALID_GRANT);
        String configured = policy.allowedRedirectUris().getFirst();
        assertKind(() -> policy.requireRedirectUri(configured + "/"), OktaError.Kind.INVALID_REQUEST);
        assertKind(() -> policy.requireRedirectUri(" " + configured), OktaError.Kind.INVALID_REQUEST);
        assertKind(() -> policy.requireRedirectUri(configured + "#fragment"), OktaError.Kind.INVALID_REQUEST);
    }

    @Test
    void refresh_rotates_tokens() {
        IssuedTokens first = service.token(cherryTestForm(policy.clientSecret(), policy.allowedEmail()));
        IssuedTokens second = service.token(new TokenForm(
                "refresh_token",
                policy.clientId(),
                policy.clientSecret(),
                null,
                null,
                first.refreshToken(),
                null,
                null));
        assertThat(second.accessToken()).isNotEqualTo(first.accessToken());
        assertThat(second.refreshToken()).isNotEqualTo(first.refreshToken());
    }

    @Test
    void redirect_allowlist_rejects_unknown_uri() {
        assertKind(() -> policy.requireRedirectUri("http://evil.example/callback"), OktaError.Kind.INVALID_REQUEST);
    }

    @Test
    void userinfo_without_bearer_is_unauthorized() {
        assertKind(() -> service.userinfo(null), OktaError.Kind.UNAUTHORIZED);
    }

    @Test
    void token_cherry_test_rejects_bad_client_secret() {
        assertKind(
                () -> service.token(cherryTestForm("wrong-secret", policy.allowedEmail())), OktaError.Kind.INVALID_CLIENT);
    }

    @Test
    void token_cherry_test_rejects_disallowed_email() {
        assertKind(
                () -> service.token(cherryTestForm(policy.clientSecret(), "other@example.com")),
                OktaError.Kind.INVALID_REQUEST);
    }

    private TokenForm cherryTestForm(String clientSecret, String email) {
        return new TokenForm("cherry_test", policy.clientId(), clientSecret, null, null, null, email, null);
    }

    private TokenForm oidcCode(String nonce) {
        String redirectUri = policy.allowedRedirectUris().getFirst();
        AuthorizeQuery query = new AuthorizeQuery(
                policy.clientId(),
                redirectUri,
                "code",
                "browser-correlation",
                "openid email",
                policy.allowedEmail(),
                null,
                nonce,
                CHALLENGE,
                "S256");
        Interaction.Redirect redirect = as(service.authorize(query), Interaction.Redirect.class);
        Map<String, String> parameters = OktaFixtures.queryParameters(redirect.location());
        assertThat(parameters).containsEntry("state", "browser-correlation");
        return new TokenForm(
                "authorization_code",
                policy.clientId(),
                policy.clientSecret(),
                parameters.get("code"),
                redirectUri,
                null,
                null,
                VERIFIER);
    }

    private static TokenForm withVerifier(TokenForm form, @Nullable String verifier) {
        return new TokenForm(
                form.grantType(),
                form.clientId(),
                form.clientSecret(),
                form.code(),
                form.redirectUri(),
                form.refreshToken(),
                form.email(),
                verifier);
    }
}
