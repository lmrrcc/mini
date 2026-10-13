package com.cherrytest.mini.okta.infrastructure;

import com.cherrytest.mini.okta.domain.IdentityPolicy;
import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.jwk.KeyUse;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import java.nio.charset.StandardCharsets;
import java.security.KeyFactory;
import java.security.NoSuchAlgorithmException;
import java.security.interfaces.RSAPrivateCrtKey;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.InvalidKeySpecException;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.RSAPublicKeySpec;
import java.time.Duration;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;

public record OktaSettings(IdentityPolicy policy, RSAKey signingKey, boolean https) {
    private static final long DEFAULT_ACCESS_TTL_SECONDS = 3600;
    private static final long DEFAULT_REFRESH_TTL_SECONDS = 28800;
    private static final int RSA_KEY_BITS = 2048;
    private static final int MINIMUM_CREDENTIAL_BYTES = 6;
    private static final int MAXIMUM_CREDENTIAL_BYTES = 256;

    public static OktaSettings from(Map<String, String> environment) {
        long accessSeconds = seconds(environment, "OKTA_ACCESS_TTL_SECS", DEFAULT_ACCESS_TTL_SECONDS);
        long refreshSeconds = seconds(environment, "OKTA_REFRESH_TTL_SECS", DEFAULT_REFRESH_TTL_SECONDS);
        RSAKey signingKey = signingKey(environment);
        String issuer = required(environment, "OKTA_ISSUER");
        String audience = required(environment, "OKTA_AUDIENCE");
        String clientId = required(environment, "OKTA_CLIENT_ID");
        String clientSecret = required(environment, "OKTA_CLIENT_SECRET");
        String allowedEmail = required(environment, "OKTA_ALLOWED_EMAIL");
        List<String> redirectUris = redirectAllowlist(environment);
        boolean cherryTestGrant = flag(environment, "OKTA_ENABLE_CHERRY_TEST_GRANT");
        boolean autoApprove = flag(environment, "OKTA_ENABLE_AUTO_APPROVE");
        String interactivePassword = optionalCredential(environment, "OKTA_INTERACTIVE_PASSWORD");
        String mfaTestCode = optionalCredential(environment, "OKTA_MFA_TEST_CODE");
        IdentityPolicy policy = new IdentityPolicy(
                issuer,
                audience,
                clientId,
                clientSecret,
                allowedEmail,
                redirectUris,
                cherryTestGrant,
                autoApprove,
                interactivePassword,
                mfaTestCode,
                environment.getOrDefault("OKTA_MFA_CONTEXT", "urn:mini:acr:mfa"),
                Duration.ofSeconds(accessSeconds),
                Duration.ofSeconds(refreshSeconds));
        return new OktaSettings(policy, signingKey, flag(environment, "HTTPS"));
    }

    static String required(Map<String, String> environment, String name) {
        String value = environment.get(name);
        if (value == null) {
            throw new StartupException("missing required environment variable " + name);
        }
        return value;
    }

    static boolean flag(Map<String, String> environment, String name) {
        String value = environment.get(name);
        return value != null && (value.equals("1") || value.equalsIgnoreCase("true"));
    }

    static long seconds(Map<String, String> environment, String name, long fallback) {
        String value = environment.get(name);
        if (value == null || value.startsWith("-")) {
            return fallback;
        }
        try {
            return Long.parseLong(value);
        } catch (NumberFormatException malformed) {
            return fallback;
        }
    }

    static @Nullable String optionalCredential(Map<String, String> environment, String name) {
        String value = environment.get(name);
        if (value == null) {
            return null;
        }
        int bytes = value.getBytes(StandardCharsets.UTF_8).length;
        boolean valid = bytes >= MINIMUM_CREDENTIAL_BYTES
                && bytes <= MAXIMUM_CREDENTIAL_BYTES
                && value.codePoints().noneMatch(Character::isISOControl);
        if (!valid) {
            throw new StartupException("invalid credential configuration " + name);
        }
        return value;
    }

    static List<String> redirectAllowlist(Map<String, String> environment) {
        List<String> entries = Arrays.stream(required(environment, "OKTA_ALLOWED_REDIRECT_URIS").split(",", -1))
                .map(String::strip)
                .filter(entry -> !entry.isEmpty())
                .toList();
        if (entries.isEmpty()) {
            throw new StartupException("OKTA_ALLOWED_REDIRECT_URIS must list at least one redirect URI");
        }
        return entries;
    }

    static RSAKey signingKey(Map<String, String> environment) {
        String pem = environment.get("OKTA_JWT_RSA_PRIVATE_KEY_PEM");
        if (pem != null) {
            return configuredKey(pem);
        }
        if (flag(environment, "MINI_DEV_EPHEMERAL_JWT")) {
            try {
                return new RSAKeyGenerator(RSA_KEY_BITS).keyID("generated-rsa").keyUse(KeyUse.SIGNATURE).generate();
            } catch (JOSEException failure) {
                throw new StartupException("failed to generate RSA signing key: " + failure.getMessage());
            }
        }
        throw new StartupException(
                "missing OKTA_JWT_RSA_PRIVATE_KEY_PEM; set MINI_DEV_EPHEMERAL_JWT=1 for ephemeral dev key");
    }

    static RSAKey configuredKey(String pem) {
        try {
            String body = pem.replaceAll("-----(BEGIN|END) PRIVATE KEY-----", "").replaceAll("\\s", "");
            KeyFactory factory = KeyFactory.getInstance("RSA");
            RSAPrivateCrtKey privateKey = (RSAPrivateCrtKey)
                    factory.generatePrivate(new PKCS8EncodedKeySpec(Base64.getDecoder().decode(body)));
            RSAPublicKey publicKey = (RSAPublicKey)
                    factory.generatePublic(new RSAPublicKeySpec(privateKey.getModulus(), privateKey.getPublicExponent()));
            return new RSAKey.Builder(publicKey)
                    .privateKey(privateKey)
                    .keyID("configured-rsa")
                    .keyUse(KeyUse.SIGNATURE)
                    .build();
        } catch (NoSuchAlgorithmException
                | InvalidKeySpecException
                | IllegalArgumentException
                | ClassCastException failure) {
            throw new StartupException("invalid OKTA_JWT_RSA_PRIVATE_KEY_PEM: " + failure.getMessage());
        }
    }

    public static final class StartupException extends RuntimeException {
        public StartupException(String message) {
            super(message);
        }
    }
}
