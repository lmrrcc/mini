package com.cherrytest.mini.wallet.domain;

import java.util.List;
import java.util.Optional;

public final class WalletPorts {
    private WalletPorts() {}

    public interface PriceFeed {
        long btcUsdt(long timestamp);
    }

    public interface Blockchain {
        long addressAmountSats(String address);
    }

    public interface Registry {
        Optional<String> ownerOf(String address);

        void register(String address, String ownerEmail);

        List<String> addressesOf(String ownerEmail);

        List<TokenBalance> tokenBalances(String address);
    }
}
