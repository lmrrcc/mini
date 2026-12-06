package com.cherrytest.mini.upstream;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class UpstreamTest {
    private static final Map<String, List<String>> KLINES = Map.of(
            "symbol", List.of("BTCUSDT"), "interval", List.of("1d"), "limit", List.of("1"));

    @Test
    void klines_follow_the_scripted_timestamps() {
        assertThat(klines(1_700_000_000_000L)).isEqualTo(new Upstream.Reply(200, List.of(List.of(0, "0", "0", "0", "68124.19"))));
        assertThat(klines(1_700_000_001_000L)).isEqualTo(new Upstream.Reply(503, Map.of("error", "test upstream unavailable")));
        assertThat(klines(1_700_000_002_000L)).isEqualTo(new Upstream.Reply(200, List.of()));
        assertThat(klines(1_700_000_003_000L).body()).isEqualTo(List.of(List.of(0, "0", "0", "0", "0")));
        assertThat(klines(1_700_000_004_000L).body()).isEqualTo(List.of(List.of(0, "0", "0", "0", "40000000")));
        assertThat(klines(1_699_913_600_000L).body()).isEqualTo(List.of(List.of(0, "0", "0", "0", "66593.20")));
    }

    @Test
    void klines_reject_a_request_that_is_not_one_daily_btc_candle() {
        assertThat(Upstream.answer("/api/v3/klines", Map.of("symbol", List.of("ETHUSDT")), null).status()).isEqualTo(400);
    }

    @Test
    void addresses_keys_health_and_unknown_paths_answer_like_the_python_stub() {
        assertThat(Upstream.answer("/address/bc1q", Map.of(), null).body())
                .isEqualTo(Map.of("chain_stats", Map.of("funded_txo_sum", 100_000_000L, "spent_txo_sum", 0)));
        assertThat(Upstream.answer("/v1/keys", Map.of(), "abc").body())
                .isEqualTo(Map.of("keys", List.of(Map.of("kty", "RSA", "alg", "RS256", "n", "abc", "e", "AQAB"))));
        assertThat(Upstream.answer("/health", Map.of(), null)).isEqualTo(new Upstream.Reply(200, Map.of("status", "ok")));
        assertThat(Upstream.answer("/missing", Map.of(), null).status()).isEqualTo(404);
    }

    @Test
    void query_parsing_drops_blank_values_and_keeps_repeats() {
        assertThat(UpstreamController.query("symbol=BTCUSDT&symbol=X&blank=&interval=1d"))
                .isEqualTo(Map.of("symbol", List.of("BTCUSDT", "X"), "interval", List.of("1d")));
    }

    private static Upstream.Reply klines(long startTime) {
        Map<String, List<String>> query = new HashMap<>(KLINES);
        query.put("startTime", List.of(Long.toString(startTime)));
        return Upstream.klines(query);
    }
}
