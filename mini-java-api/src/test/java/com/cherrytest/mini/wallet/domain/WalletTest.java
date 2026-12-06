package com.cherrytest.mini.wallet.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

class WalletTest {
    @Test
    void greet_formats_message() {
        assertThat(Wallet.greet("world")).isEqualTo("hello, world");
    }

    @Test
    void greet_via_cherry_test_helper() {
        assertThat(Wallet.greet("integration")).isEqualTo("hello, integration");
    }

    @Test
    void compute_usdt_from_sats_uses_mcap_rate() {
        double usdt = Wallet.computeUsdtFromSats(150_000, 6_500_000);
        assertThat(Math.abs(usdt - 150_000.0 / 6_500_000.0)).isLessThan(Math.ulp(1.0));
    }

    @Test
    void compute_usdt_from_sats_rejects_zero_rate() {
        assertThatThrownBy(() -> Wallet.computeUsdtFromSats(150_000, 0)).isInstanceOf(WalletException.class);
    }

    @Test
    void compute_change_percent_rises_when_a_usdt_buys_fewer_sats() {
        assertThat(Math.abs(Wallet.computeChangePercent(1_000, 1_100) - 10.0)).isLessThan(1e-9);
    }

    @Test
    void compute_change_percent_falls_when_a_usdt_buys_more_sats() {
        assertThat(Math.abs(Wallet.computeChangePercent(1_000, 900) + 10.0)).isLessThan(1e-9);
    }

    @Test
    void compute_change_percent_rejects_zero_rate() {
        assertThatThrownBy(() -> Wallet.computeChangePercent(0, 900)).isInstanceOf(WalletException.class);
    }

    @Test
    void previous_day_is_one_day_earlier() {
        assertThat(Wallet.previousDay(1_710_000_000L)).hasValue(1_710_000_000L - Wallet.DAY_SECONDS);
        assertThat(Wallet.previousDay(Wallet.TIMESTAMP_MIN + Wallet.DAY_SECONDS)).hasValue(Wallet.TIMESTAMP_MIN);
    }

    @Test
    void previous_day_stops_at_the_first_allowed_day() {
        assertThat(Wallet.previousDay(Wallet.TIMESTAMP_MIN + Wallet.DAY_SECONDS - 1)).isEmpty();
        assertThat(Wallet.previousDay(0)).isEmpty();
    }

    @Test
    void validate_bitcoin_address_accepts_segwit() {
        assertThatCode(() -> Wallet.validateBitcoinAddress("bc1qxy2kgdygjrsqtzq2n0yrf2493p83kkfjhx0wlh"))
                .doesNotThrowAnyException();
    }

    @Test
    void validate_bitcoin_address_rejects_empty() {
        assertThatThrownBy(() -> Wallet.validateBitcoinAddress("  ")).isInstanceOf(WalletException.class);
    }

    @Test
    void validate_timestamp_accepts_known_epoch() {
        assertThatCode(() -> Wallet.validateTimestamp(1_710_000_000)).doesNotThrowAnyException();
    }

    @Test
    void validate_timestamp_rejects_future_epoch() {
        assertThatThrownBy(() -> Wallet.validateTimestamp(9_999_999_999L)).isInstanceOf(WalletException.class);
    }
}
