package com.cherrytest.mini.upstream;

import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;

public final class Upstream {
    private static final long UNAVAILABLE = 1_700_000_001L;
    private static final long EMPTY = 1_700_000_002L;
    private static final long ZERO_CLOSE = 1_700_000_003L;
    private static final long TINY_RATE = 1_700_000_004L;
    private static final long MILLISECONDS_PER_SECOND = 1000L;
    private static final long FUNDED_SATOSHIS = 100_000_000L;
    private static final Map<String, List<String>> CLOSES =
            Map.of("BTCUSDT", List.of("40000000", "68124.19"), "ETHUSDT", List.of("400000000", "3406.21"));

    private Upstream() {}

    public record Reply(int status, Object body) {}

    public static Reply answer(String path, Map<String, List<String>> query, @Nullable String rsaModulus) {
        return switch (path) {
            case "/api/v3/klines" -> klines(query);
            case "/v1/keys" -> new Reply(200, Map.of("keys", List.of(key(rsaModulus))));
            case "/health" -> new Reply(200, Map.of("status", "ok"));
            default -> path.startsWith("/address/")
                    ? new Reply(200, Map.of("chain_stats", Map.of("funded_txo_sum", FUNDED_SATOSHIS, "spent_txo_sum", 0)))
                    : new Reply(404, Map.of("error", "unknown test upstream path"));
        };
    }

    static Reply klines(Map<String, List<String>> query) {
        List<String> symbols = query.getOrDefault("symbol", List.of());
        List<String> closes = symbols.size() == 1 ? CLOSES.getOrDefault(symbols.getFirst(), List.of()) : List.of();
        boolean wellFormed = !closes.isEmpty()
                && List.of("1d").equals(query.get("interval"))
                && List.of("1").equals(query.get("limit"));
        List<String> start = query.get("startTime");
        if (!wellFormed || start == null || start.isEmpty()) {
            return new Reply(400, Map.of("error", "incorrect upstream request"));
        }
        long timestamp = Math.floorDiv(Long.parseLong(start.getFirst()), MILLISECONDS_PER_SECOND);
        if (timestamp == UNAVAILABLE) {
            return new Reply(503, Map.of("error", "test upstream unavailable"));
        }
        if (timestamp == EMPTY) {
            return new Reply(200, List.of());
        }
        String close = timestamp == ZERO_CLOSE ? "0" : timestamp == TINY_RATE ? closes.getFirst() : closes.getLast();
        return new Reply(200, List.of(List.of(0, "0", "0", "0", close)));
    }

    private static Map<String, String> key(@Nullable String rsaModulus) {
        if (rsaModulus == null) {
            throw new IllegalStateException("TEST_RSA_MODULUS is not set");
        }
        return Map.of("kty", "RSA", "alg", "RS256", "n", rsaModulus, "e", "AQAB");
    }
}
