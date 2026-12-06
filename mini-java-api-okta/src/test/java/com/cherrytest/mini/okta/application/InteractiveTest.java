package com.cherrytest.mini.okta.application;

import static com.cherrytest.mini.okta.OktaFixtures.START;
import static com.cherrytest.mini.okta.OktaFixtures.as;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.cherrytest.mini.okta.OktaFixtures;
import com.cherrytest.mini.okta.domain.AuthorizeQuery;
import com.cherrytest.mini.okta.domain.IdentityPolicy;
import com.cherrytest.mini.okta.domain.LoginForm;
import com.cherrytest.mini.okta.domain.OktaError;
import com.cherrytest.mini.okta.domain.PendingAuthorization;
import com.cherrytest.mini.okta.domain.TokenForm;
import com.cherrytest.mini.okta.infrastructure.LoginPageHtml;
import com.cherrytest.mini.okta.infrastructure.OktaSettings;
import com.nimbusds.jose.JOSEException;
import java.text.ParseException;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

class InteractiveTest {
    private final OktaFixtures.MutableClock clock = new OktaFixtures.MutableClock(START);
    private final OktaSettings settings = OktaFixtures.settings(Map.of(
            "OKTA_INTERACTIVE_PASSWORD", UUID.randomUUID().toString(),
            "OKTA_MFA_TEST_CODE", UUID.randomUUID().toString()));
    private final IdentityPolicy policy = settings.policy();
    private final OktaService service = OktaFixtures.service(settings, clock);

    private record Begun(LoginForm form, List<String> cookies, Interaction.LoginPage page) {}

    @Test
    void explicit_login_and_consent_preserve_password_only_claims() throws ParseException, JOSEException {
        Begun begun = begin();
        String html = LoginPageHtml.render(begun.page()).html();
        assertThat(html).contains("Sign in and allow").contains("Deny");
        Map<String, Object> claims = claims(service.complete(begun.form(), begun.cookies()));
        assertThat(claims).containsEntry("amr", List.of("pwd")).doesNotContainKey("acr").containsEntry("nonce", "nonce");
    }

    @Test
    void checked_second_factor_is_required_for_mfa_claims() throws ParseException, JOSEException {
        Begun begun = begin();
        Interaction rejected = service.complete(withSecondFactor(begun.form(), "incorrect"), begun.cookies());
        assertThat(rejected).isInstanceOf(Interaction.LoginPage.class);
        assertThat(service.authorizationCodeCount()).isZero();
        Map<String, Object> claims = claims(
                service.complete(withSecondFactor(begun.form(), policy.mfaTestCode()), begun.cookies()));
        assertThat(claims).containsEntry("amr", List.of("pwd", "mfa")).containsEntry("acr", policy.mfaContext());
        long now = clock.instant().getEpochSecond();
        assertThat(as(claims.get("auth_time"), Long.class)).isBetween(now - 10, now);
    }

    @Test
    void missing_browser_cookie_cannot_consume_an_authorization() {
        Begun begun = begin();
        assertThatThrownBy(() -> service.complete(begun.form(), List.of())).isInstanceOf(OktaError.class);
        assertThat(service.pendingAuthorizationCount()).isEqualTo(1);
        assertThat(service.authorizationCodeCount()).isZero();
    }

    @Test
    void denial_preserves_state_without_issuing_a_code_and_cannot_replay() {
        Begun begun = begin();
        LoginForm denial = new LoginForm(begun.form().flow(), null, null, null, "deny");
        Interaction.Redirect redirect = as(service.complete(denial, begun.cookies()), Interaction.Redirect.class);
        assertThat(redirect.location()).contains("error=access_denied").contains("state=correlation");
        assertThat(service.authorizationCodeCount()).isZero();
        assertThatThrownBy(() -> service.complete(denial, begun.cookies())).isInstanceOf(OktaError.class);
    }

    @Test
    void expired_or_exhausted_flow_cannot_issue_a_code() {
        Begun expiring = begin();
        clock.advance(Duration.ofSeconds(PendingAuthorization.LIFETIME_SECONDS));
        assertThatThrownBy(() -> service.complete(expiring.form(), expiring.cookies())).isInstanceOf(OktaError.class);
        Begun exhausted = begin();
        LoginForm wrongPassword = new LoginForm(exhausted.form().flow(), policy.allowedEmail(), "not-the-password", null, "allow");
        for (int attempt = 0; attempt < 5; attempt++) {
            assertThat(service.complete(wrongPassword, exhausted.cookies())).isInstanceOf(Interaction.LoginPage.class);
        }
        assertThatThrownBy(() -> service.complete(exhausted.form(), exhausted.cookies())).isInstanceOf(OktaError.class);
        assertThat(service.authorizationCodeCount()).isZero();
    }

    private Begun begin() {
        AuthorizeQuery query = new AuthorizeQuery(
                policy.clientId(),
                policy.allowedRedirectUris().getFirst(),
                "code",
                "correlation",
                "openid email",
                policy.allowedEmail(),
                "1",
                "nonce",
                null,
                null);
        Interaction.LoginPage page = as(service.authorize(query), Interaction.LoginPage.class);
        String cookie = Objects.requireNonNull(page.cookie(), "cookie").split(";", 2)[0];
        String flow = cookie.split("=", 2)[0].substring("mini_oidc_".length());
        LoginForm form = new LoginForm(flow, policy.allowedEmail(), policy.interactivePassword(), null, "allow");
        return new Begun(form, List.of(cookie), page);
    }

    private Map<String, Object> claims(Interaction completed) throws ParseException, JOSEException {
        Interaction.Redirect redirect = as(completed, Interaction.Redirect.class);
        Map<String, String> query = OktaFixtures.queryParameters(redirect.location());
        IssuedTokens tokens = service.token(new TokenForm(
                "authorization_code",
                policy.clientId(),
                policy.clientSecret(),
                query.get("code"),
                policy.allowedRedirectUris().getFirst(),
                null,
                null,
                null));
        Map<String, Object> claims = OktaFixtures.verifiedClaims(settings, tokens.idToken());
        assertThat(claims).containsEntry("aud", policy.clientId());
        return claims;
    }

    private static LoginForm withSecondFactor(LoginForm form, @Nullable String code) {
        return new LoginForm(form.flow(), form.email(), form.password(), code, form.decision());
    }
}
