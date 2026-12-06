package com.cherrytest.mini.okta.infrastructure;

import com.cherrytest.mini.okta.application.AccessClaims;
import com.cherrytest.mini.okta.application.IdentityClaims;
import com.cherrytest.mini.okta.application.PublishedKey;
import com.cherrytest.mini.okta.application.TokenSigner;
import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JOSEObjectType;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.JWSObject;
import com.nimbusds.jose.JWSSigner;
import com.nimbusds.jose.JWSVerifier;
import com.nimbusds.jose.Payload;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.crypto.RSASSAVerifier;
import com.nimbusds.jose.jwk.RSAKey;
import java.text.ParseException;
import java.util.LinkedHashMap;
import java.util.Map;

public final class NimbusTokenSigner implements TokenSigner {
    private static final long LEEWAY_SECONDS = 60;
    private final RSAKey key;
    private final JWSSigner signer;
    private final JWSVerifier verifier;

    private NimbusTokenSigner(RSAKey key, JWSSigner signer, JWSVerifier verifier) {
        this.key = key;
        this.signer = signer;
        this.verifier = verifier;
    }

    public static NimbusTokenSigner create(RSAKey key) {
        try {
            return new NimbusTokenSigner(key, new RSASSASigner(key), new RSASSAVerifier(key.toRSAPublicKey()));
        } catch (JOSEException failure) {
            throw new OktaSettings.StartupException("failed to load RSA encoding key: " + failure.getMessage());
        }
    }

    @Override
    public String signAccess(AccessClaims claims) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("iss", claims.issuer());
        payload.put("aud", claims.audience());
        payload.put("sub", claims.subject());
        payload.put("email", claims.email());
        payload.put("exp", claims.expiresAt());
        payload.put("iat", claims.issuedAt());
        payload.put("jti", claims.tokenIdentifier());
        return sign(payload);
    }

    @Override
    public String signIdentity(IdentityClaims claims) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("iss", claims.issuer());
        payload.put("sub", claims.subject());
        payload.put("aud", claims.audience());
        payload.put("exp", claims.expiresAt());
        payload.put("iat", claims.issuedAt());
        payload.put("auth_time", claims.authTime());
        String nonce = claims.nonce();
        if (nonce != null) {
            payload.put("nonce", nonce);
        }
        payload.put("amr", claims.methods());
        String context = claims.context();
        if (context != null) {
            payload.put("acr", context);
        }
        payload.put("email", claims.email());
        payload.put("email_verified", claims.emailVerified());
        return sign(payload);
    }

    @Override
    public String verifiedEmail(String token, String issuer, String audience, long now) {
        JWSObject object;
        try {
            object = JWSObject.parse(token);
        } catch (ParseException malformed) {
            throw new VerificationFailure("InvalidToken", malformed);
        }
        if (!JWSAlgorithm.RS256.equals(object.getHeader().getAlgorithm())) {
            throw new VerificationFailure("InvalidAlgorithm");
        }
        try {
            if (!object.verify(verifier)) {
                throw new VerificationFailure("InvalidSignature");
            }
        } catch (JOSEException failure) {
            throw new VerificationFailure("InvalidSignature", failure);
        }
        Map<String, Object> claims = object.getPayload().toJSONObject();
        if (claims == null) {
            throw new VerificationFailure("InvalidClaimFormat");
        }
        long expiresAt = unsigned(claims, "exp");
        if (expiresAt < now - LEEWAY_SECONDS) {
            throw new VerificationFailure("ExpiredSignature");
        }
        if (!issuer.equals(claims.get("iss"))) {
            throw new VerificationFailure("InvalidIssuer");
        }
        if (!audience.equals(claims.get("aud"))) {
            throw new VerificationFailure("InvalidAudience");
        }
        text(claims, "sub");
        unsigned(claims, "iat");
        text(claims, "jti");
        return text(claims, "email");
    }

    @Override
    public PublishedKey publishedKey() {
        return new PublishedKey(
                "RSA", key.getKeyID(), "RS256", "sig", key.getModulus().toString(), key.getPublicExponent().toString());
    }

    private String sign(Map<String, Object> payload) {
        JWSHeader header = new JWSHeader.Builder(JWSAlgorithm.RS256)
                .type(JOSEObjectType.JWT)
                .keyID(key.getKeyID())
                .build();
        JWSObject object = new JWSObject(header, new Payload(payload));
        try {
            object.sign(signer);
        } catch (JOSEException failure) {
            throw new SigningFailure(failure);
        }
        return object.serialize();
    }

    private static long unsigned(Map<String, Object> claims, String name) {
        if (claims.get(name) instanceof Long value && value >= 0) {
            return value;
        }
        throw new VerificationFailure("missing or invalid claim " + name);
    }

    private static String text(Map<String, Object> claims, String name) {
        if (claims.get(name) instanceof String value) {
            return value;
        }
        throw new VerificationFailure("missing or invalid claim " + name);
    }
}
