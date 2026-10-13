package com.cherrytest.mini.wallet.infrastructure;

import static org.assertj.core.api.Assertions.assertThat;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JOSEObjectType;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.JWSObject;
import com.nimbusds.jose.Payload;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;

class JwtVerifierTest {
    private static final String ISSUER = "http://127.0.0.1:3100/oauth2/default";
    private static final String AUDIENCE = "mini-java-api";
    private static final Instant NOW = Instant.parse("2026-10-13T08:00:00Z");
    private final RSAKey key = generated();
    private final JwtVerifier verifier =
            new JwtVerifier(key.toPublicJWK(), ISSUER, AUDIENCE, Clock.fixed(NOW, ZoneOffset.UTC));

    @Test
    void accepts_a_token_minted_by_the_okta_mock() throws JOSEException {
        assertThat(verifier.email("Bearer " + token(claims(NOW.getEpochSecond() + 3600), key))).contains("luca@email.com");
    }

    @Test
    void accepts_a_token_inside_the_sixty_second_leeway() throws JOSEException {
        assertThat(verifier.email("Bearer " + token(claims(NOW.getEpochSecond() - 60), key))).isPresent();
        assertThat(verifier.email("Bearer " + token(claims(NOW.getEpochSecond() - 61), key))).isEmpty();
    }

    @Test
    void rejects_the_wrong_issuer_audience_or_a_missing_email() throws JOSEException {
        Map<String, Object> issuer = claims(NOW.getEpochSecond() + 3600);
        issuer.put("iss", "http://evil.example");
        Map<String, Object> audience = claims(NOW.getEpochSecond() + 3600);
        audience.put("aud", "someone-else");
        Map<String, Object> anonymous = claims(NOW.getEpochSecond() + 3600);
        anonymous.remove("email");
        assertThat(verifier.email("Bearer " + token(issuer, key))).isEmpty();
        assertThat(verifier.email("Bearer " + token(audience, key))).isEmpty();
        assertThat(verifier.email("Bearer " + token(anonymous, key))).isEmpty();
    }

    @Test
    void rejects_a_token_signed_by_another_key_or_without_a_bearer_prefix() throws JOSEException {
        String foreign = token(claims(NOW.getEpochSecond() + 3600), generated());
        assertThat(verifier.email("Bearer " + foreign)).isEmpty();
        assertThat(verifier.email(token(claims(NOW.getEpochSecond() + 3600), key))).isEmpty();
        assertThat(verifier.email(null)).isEmpty();
    }

    private static Map<String, Object> claims(long expiresAt) {
        Map<String, Object> claims = new LinkedHashMap<>();
        claims.put("iss", ISSUER);
        claims.put("aud", AUDIENCE);
        claims.put("sub", "user:luca@email.com");
        claims.put("email", "luca@email.com");
        claims.put("exp", expiresAt);
        claims.put("iat", expiresAt - 3600);
        claims.put("jti", "a3f1c6de-0b6c-4c1e-9f0f-5a0d5f7c2b11");
        return claims;
    }

    private static String token(Map<String, Object> claims, RSAKey signingKey) throws JOSEException {
        JWSObject object = new JWSObject(
                new JWSHeader.Builder(JWSAlgorithm.RS256)
                        .type(JOSEObjectType.JWT)
                        .keyID(signingKey.getKeyID())
                        .build(),
                new Payload(claims));
        object.sign(new RSASSASigner(signingKey));
        return object.serialize();
    }

    private static RSAKey generated() {
        try {
            return new RSAKeyGenerator(2048).keyID("generated-rsa").generate();
        } catch (JOSEException failure) {
            throw new IllegalStateException(failure);
        }
    }
}
