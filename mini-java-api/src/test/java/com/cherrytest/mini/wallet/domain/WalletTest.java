package com.cherrytest.mini.wallet.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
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
    void sum_address_amounts_adds_every_address() {
        assertThat(Wallet.sumAddressAmounts(List.of(150_000L, 50_000L, 1L))).isEqualTo(200_001L);
    }

    @Test
    void sum_address_amounts_of_no_address_is_zero() {
        assertThat(Wallet.sumAddressAmounts(List.of())).isZero();
    }

    @Test
    void sum_address_amounts_stops_at_the_largest_amount() {
        assertThat(Wallet.sumAddressAmounts(List.of(Long.MAX_VALUE, 1L))).isEqualTo(Long.MAX_VALUE);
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
