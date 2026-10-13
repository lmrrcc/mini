package com.cherrytest.mini.okta;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.cherrytest.mini.okta.application.OktaService;
import com.cherrytest.mini.okta.domain.OktaError;
import com.cherrytest.mini.okta.infrastructure.NimbusTokenSigner;
import com.cherrytest.mini.okta.infrastructure.OktaSettings;
import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JWSObject;
import com.nimbusds.jose.crypto.RSASSAVerifier;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.text.ParseException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.jspecify.annotations.Nullable;

public final class OktaFixtures {
    public static final String VERIFIER = "dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk";
    public static final String CHALLENGE = "E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM";
    public static final Instant START = Instant.parse("2026-10-13T08:00:00Z");

    private OktaFixtures() {}

    public static Map<String, String> environment() {
        return Map.of(
                "OKTA_ISSUER", "http://127.0.0.1:3100/oauth2/default",
                "OKTA_AUDIENCE", "mini-java-api",
                "OKTA_CLIENT_ID", "mini-test-client",
                "OKTA_CLIENT_SECRET", "mini-test-secret",
                "OKTA_ALLOWED_EMAIL", "luca@email.com",
                "OKTA_ALLOWED_REDIRECT_URIS", "http://127.0.0.1:3101/callback,http://localhost:3101/callback",
                "OKTA_ENABLE_CHERRY_TEST_GRANT", "1",
                "MINI_DEV_EPHEMERAL_JWT", "1");
    }

    public static OktaSettings settings(Map<String, String> overrides) {
        Map<String, String> environment = new HashMap<>(environment());
        environment.putAll(overrides);
        return OktaSettings.from(environment);
    }

    public static OktaService service(OktaSettings settings, Clock clock) {
        return new OktaService(settings.policy(), NimbusTokenSigner.create(settings.signingKey()), clock, new SecureRandom());
    }

    public static Map<String, Object> verifiedClaims(OktaSettings settings, @Nullable String token)
            throws ParseException, JOSEException {
        JWSObject object = JWSObject.parse(Objects.requireNonNull(token, "token"));
        assertThat(object.verify(new RSASSAVerifier(settings.signingKey().toRSAPublicKey()))).isTrue();
        return Objects.requireNonNull(object.getPayload().toJSONObject(), "claims");
    }

    public static Map<String, String> queryParameters(String location) {
        String query = Objects.requireNonNull(URI.create(location).getRawQuery(), "query");
        return Arrays.stream(query.split("&", -1))
                .map(pair -> pair.split("=", 2))
                .collect(Collectors.toMap(
                        pair -> URLDecoder.decode(pair[0], StandardCharsets.UTF_8),
                        pair -> URLDecoder.decode(pair.length > 1 ? pair[1] : "", StandardCharsets.UTF_8)));
    }

    public static <T> T as(@Nullable Object value, Class<T> type) {
        assertThat(value).isInstanceOf(type);
        return type.cast(Objects.requireNonNull(value, "value"));
    }

    public static void assertKind(ThrowingCallable call, OktaError.Kind kind) {
        assertThatThrownBy(call).isInstanceOfSatisfying(OktaError.class, error -> assertThat(error.kind()).isEqualTo(kind));
    }

    public static final class MutableClock extends Clock {
        private Instant instant;

        public MutableClock(Instant instant) {
            this.instant = instant;
        }

        public void advance(Duration duration) {
            instant = instant.plus(duration);
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return instant;
        }
    }
}
