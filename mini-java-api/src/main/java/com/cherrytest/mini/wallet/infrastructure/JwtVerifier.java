package com.cherrytest.mini.wallet.infrastructure;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.crypto.RSASSAVerifier;
import com.nimbusds.jose.jwk.JWK;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.text.ParseException;
import java.time.Clock;
import java.time.Instant;
import java.util.Optional;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

final class JwtVerifier {
    private static final Logger LOG = LoggerFactory.getLogger(JwtVerifier.class);
    private static final long LEEWAY_SECONDS = 60;
    private final RSASSAVerifier verifier;
    private final String issuer;
    private final String audience;
    private final Clock clock;

    JwtVerifier(RSAKey key, String issuer, String audience, Clock clock) {
        try {
            this.verifier = new RSASSAVerifier(key);
        } catch (JOSEException exception) {
            throw new Settings.StartupException("invalid JWKS RSA components: " + exception.getMessage());
        }
        this.issuer = issuer;
        this.audience = audience;
        this.clock = clock;
    }

    static JwtVerifier load(HttpClient client, Settings settings, Clock clock) {
        String url = settings.jwksUrl();
        HttpResponse<String> response;
        try {
            response = client.send(HttpRequest.newBuilder(URI.create(url)).build(), HttpResponse.BodyHandlers.ofString());
        } catch (IOException exception) {
            throw new Settings.StartupException("failed to fetch JWKS from " + url + ": " + exception.getMessage());
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new Settings.StartupException("failed to fetch JWKS from " + url + ": interrupted");
        }
        if (response.statusCode() < 200 || response.statusCode() > 299) {
            throw new Settings.StartupException("JWKS endpoint " + url + " returned " + response.statusCode());
        }
        JWKSet keys;
        try {
            keys = JWKSet.parse(response.body());
        } catch (ParseException exception) {
            throw new Settings.StartupException("failed to parse JWKS from " + url + ": " + exception.getMessage());
        }
        RSAKey key = keys.getKeys().stream()
                .filter(entry -> entry instanceof RSAKey)
                .filter(entry -> JWSAlgorithm.RS256.equals(entry.getAlgorithm()))
                .map(JWK::toRSAKey)
                .findFirst()
                .orElseThrow(() -> new Settings.StartupException("JWKS from " + url + " missing RS256 RSA key"));
        return new JwtVerifier(key, settings.issuer(), settings.audience(), clock);
    }

    Optional<String> email(@Nullable String authorization) {
        if (authorization == null || !authorization.startsWith("Bearer ")) {
            return Optional.empty();
        }
        String token = authorization.substring("Bearer ".length()).strip();
        try {
            SignedJWT jwt = SignedJWT.parse(token);
            if (!JWSAlgorithm.RS256.equals(jwt.getHeader().getAlgorithm()) || !jwt.verify(verifier)) {
                return reject("invalid signature");
            }
            JWTClaimsSet claims = jwt.getJWTClaimsSet();
            Instant expiry = expiry(jwt);
            if (expiry == null || expiry.plusSeconds(LEEWAY_SECONDS).isBefore(clock.instant())) {
                return reject("expired");
            }
            if (!issuer.equals(claims.getIssuer())) {
                return reject("issuer");
            }
            if (claims.getAudience() == null || !claims.getAudience().contains(audience)) {
                return reject("audience");
            }
            String email = claims.getStringClaim("email");
            return email == null ? reject("missing email") : Optional.of(email);
        } catch (ParseException | JOSEException exception) {
            return reject(String.valueOf(exception.getMessage()));
        }
    }

    private static @Nullable Instant expiry(SignedJWT jwt) {
        return jwt.getPayload().toJSONObject().get("exp") instanceof Long seconds && seconds >= 0
                ? Instant.ofEpochSecond(seconds)
                : null;
    }

    private static Optional<String> reject(String reason) {
        LOG.atWarn().addKeyValue("error", reason).log("jwt validation failed");
        return Optional.empty();
    }
}
