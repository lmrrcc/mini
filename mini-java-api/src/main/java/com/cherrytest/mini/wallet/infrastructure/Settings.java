package com.cherrytest.mini.wallet.infrastructure;

import java.util.Map;
import org.jspecify.annotations.Nullable;

public record Settings(
        String address,
        String mcapUrl,
        String blockchainApiBase,
        String issuer,
        String audience,
        String jwksUrl,
        String databaseUrl,
        boolean https) {
    static final String DEFAULT_ADDRESS = "0.0.0.0:3000";
    static final String DEFAULT_BLOCKCHAIN = "https://blockstream.info/api";

    public static Settings from(Map<String, String> environment) {
        String issuer = trimEnd(required(environment, "OKTA_ISSUER").strip());
        String jwks = environment.getOrDefault("OKTA_JWKS_URL", "").strip();
        String databaseUrl = required(environment, "DATABASE_URL");
        if (flag(environment, "MINI_REQUIRE_DB_TLS") && !databaseUrl.contains("sslmode=require")) {
            throw new StartupException("DATABASE_URL must include sslmode=require when MINI_REQUIRE_DB_TLS=1");
        }
        return new Settings(
                environment.getOrDefault("MINI_JAVA_ADDR", DEFAULT_ADDRESS),
                serviceUrl(environment, "MCAP_URL", required(environment, "MCAP_URL")),
                blockchainBase(environment),
                issuer,
                required(environment, "OKTA_AUDIENCE"),
                jwks.isEmpty() ? issuer + "/v1/keys" : jwks,
                databaseUrl,
                flag(environment, "HTTPS"));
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

    static String serviceUrl(Map<String, String> environment, String name, String raw) {
        String trimmed = trimEnd(raw.strip());
        if (trimmed.isEmpty()) {
            throw new StartupException(name + " must not be empty");
        }
        if (flag(environment, "MINI_REQUIRE_HTTPS_UPSTREAM") && trimmed.startsWith("http://")) {
            throw new StartupException(name + " must use https when MINI_REQUIRE_HTTPS_UPSTREAM=1");
        }
        return trimmed;
    }

    static String blockchainBase(Map<String, String> environment) {
        @Nullable String raw = environment.get("BLOCKCHAIN_API_BASE");
        if (raw != null) {
            return serviceUrl(environment, "BLOCKCHAIN_API_BASE", raw);
        }
        if (flag(environment, "MINI_DEV_DEFAULTS")) {
            return DEFAULT_BLOCKCHAIN;
        }
        throw new StartupException("missing required environment variable BLOCKCHAIN_API_BASE");
    }

    static String trimEnd(String value) {
        int end = value.length();
        while (end > 0 && value.charAt(end - 1) == '/') {
            end--;
        }
        return value.substring(0, end);
    }

    public static final class StartupException extends RuntimeException {
        public StartupException(String message) {
            super(message);
        }
    }
}
