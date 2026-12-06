package com.cherrytest.mini.wallet.application;

import static org.assertj.core.api.Assertions.assertThat;

import com.cherrytest.mini.wallet.domain.AddressValue;
import com.cherrytest.mini.wallet.domain.TokenBalance;
import com.cherrytest.mini.wallet.domain.Wallet;
import com.cherrytest.mini.wallet.domain.WalletPorts;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class WalletServiceTest {
    private static final String ADDRESS = "bc1qxy2kgdygjrsqtzq2n0yrf2493p83kkfjhx0wlh";
    private static final long DAY = 1_710_000_000L;

    @Test
    void address_value_compares_the_rate_with_the_day_before() {
        WalletService wallet = wallet(Map.of(DAY, 1_000L, DAY - Wallet.DAY_SECONDS, 1_100L));
        AddressValue value = wallet.addressValue(ADDRESS, DAY);
        assertThat(value.usdt()).isEqualTo(150.0);
        double change = Objects.requireNonNull(value.changePercent());
        assertThat(Math.abs(change - 10.0)).isLessThan(1e-9);
    }

    @Test
    void address_value_has_no_change_on_the_first_allowed_day() {
        WalletService wallet = wallet(Map.of(Wallet.TIMESTAMP_MIN, 1_000L));
        AddressValue value = wallet.addressValue(ADDRESS, Wallet.TIMESTAMP_MIN);
        assertThat(value.usdt()).isEqualTo(150.0);
        assertThat(value.changePercent()).isNull();
    }

    private static WalletService wallet(Map<Long, Long> rates) {
        WalletPorts.PriceFeed prices = timestamp -> {
            Long rate = rates.get(timestamp);
            if (rate == null) {
                throw new IllegalStateException("unexpected rate request " + timestamp);
            }
            return rate;
        };
        return new WalletService(prices, address -> 150_000L, new WalletPorts.Registry() {
            @Override
            public Optional<String> ownerOf(String address) {
                return Optional.empty();
            }

            @Override
            public void register(String address, String ownerEmail) {}

            @Override
            public List<String> addressesOf(String ownerEmail) {
                return List.of();
            }

            @Override
            public List<TokenBalance> tokenBalances(String address) {
                return List.of();
            }
        });
    }
}
