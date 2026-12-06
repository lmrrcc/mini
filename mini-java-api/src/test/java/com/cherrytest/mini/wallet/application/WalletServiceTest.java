package com.cherrytest.mini.wallet.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.cherrytest.mini.wallet.domain.PortfolioTotal;
import com.cherrytest.mini.wallet.domain.TokenBalance;
import com.cherrytest.mini.wallet.domain.WalletError;
import com.cherrytest.mini.wallet.domain.WalletException;
import com.cherrytest.mini.wallet.domain.WalletPorts;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class WalletServiceTest {
    private static final long TIMESTAMP = 1_710_000_000L;
    private static final String OWNER = "owner@example.com";

    @Test
    void portfolio_total_adds_the_registered_addresses() {
        WalletService wallet = wallet(Map.of("bc1qfirst", 150_000L, "bc1qsecond", 50_000L), 1_000L);
        PortfolioTotal total = wallet.portfolioTotal(OWNER, TIMESTAMP);
        assertThat(total).isEqualTo(new PortfolioTotal(2, 200_000L, 200.0));
    }

    @Test
    void portfolio_total_counts_an_empty_address_as_zero() {
        WalletService wallet = wallet(Map.of("bc1qfirst", 150_000L, "bc1qempty", 0L), 1_000L);
        PortfolioTotal total = wallet.portfolioTotal(OWNER, TIMESTAMP);
        assertThat(total).isEqualTo(new PortfolioTotal(2, 150_000L, 150.0));
    }

    @Test
    void portfolio_total_without_addresses_is_zero() {
        PortfolioTotal total = wallet(Map.of(), 1_000L).portfolioTotal(OWNER, TIMESTAMP);
        assertThat(total).isEqualTo(new PortfolioTotal(0, 0L, 0.0));
    }

    @Test
    void portfolio_total_rejects_a_timestamp_out_of_range() {
        assertThatThrownBy(() -> wallet(Map.of(), 1_000L).portfolioTotal(OWNER, 99_999_999_999L))
                .isInstanceOfSatisfying(WalletException.class, failure -> assertThat(failure.error())
                        .isEqualTo(WalletError.INVALID_TIMESTAMP));
    }

    @Test
    void portfolio_total_reports_an_unavailable_blockchain() {
        WalletPorts.Blockchain down = address -> {
            throw new WalletException(WalletError.BLOCKCHAIN_UNAVAILABLE);
        };
        WalletService wallet = new WalletService(timestamp -> 1_000L, down, registry(List.of("bc1qfirst")));
        assertThatThrownBy(() -> wallet.portfolioTotal(OWNER, TIMESTAMP))
                .isInstanceOfSatisfying(WalletException.class, failure -> assertThat(failure.error())
                        .isEqualTo(WalletError.BLOCKCHAIN_UNAVAILABLE));
    }

    private static WalletService wallet(Map<String, Long> balances, long btcUsdt) {
        WalletPorts.Blockchain blockchain = address -> {
            long balance = balances.getOrDefault(address, 0L);
            if (balance == 0) {
                throw new WalletException(WalletError.ADDRESS_NOT_FOUND);
            }
            return balance;
        };
        return new WalletService(
                timestamp -> btcUsdt, blockchain, registry(balances.keySet().stream().sorted().toList()));
    }

    private static WalletPorts.Registry registry(List<String> addresses) {
        return new WalletPorts.Registry() {
            @Override
            public Optional<String> ownerOf(String address) {
                return Optional.empty();
            }

            @Override
            public void register(String address, String ownerEmail) {}

            @Override
            public List<String> addressesOf(String ownerEmail) {
                return ownerEmail.equals(OWNER) ? addresses : List.of();
            }

            @Override
            public List<TokenBalance> tokenBalances(String address) {
                return List.of();
            }
        };
    }
}
