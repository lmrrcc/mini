package com.cherrytest.mini.wallet.application;

import com.cherrytest.mini.wallet.domain.AddressValue;
import com.cherrytest.mini.wallet.domain.PortfolioTotal;
import com.cherrytest.mini.wallet.domain.TokenBalance;
import com.cherrytest.mini.wallet.domain.Wallet;
import com.cherrytest.mini.wallet.domain.WalletError;
import com.cherrytest.mini.wallet.domain.WalletException;
import com.cherrytest.mini.wallet.domain.WalletPorts;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

public final class WalletService {
    private final WalletPorts.PriceFeed prices;
    private final WalletPorts.Blockchain blockchain;
    private final WalletPorts.Registry registry;

    public WalletService(WalletPorts.PriceFeed prices, WalletPorts.Blockchain blockchain, WalletPorts.Registry registry) {
        this.prices = prices;
        this.blockchain = blockchain;
        this.registry = registry;
    }

    public AddressValue addressValue(String address, long timestamp) {
        Wallet.validateBitcoinAddress(address);
        Wallet.validateTimestamp(timestamp);
        long btcUsdt = prices.btcUsdt(timestamp);
        long amount = blockchain.addressAmountSats(address);
        double usdt = Wallet.computeUsdtFromSats(amount, btcUsdt);
        List<TokenBalance> tokens = registry.tokenBalances(address.strip());
        return new AddressValue(address, amount, usdt, tokens.isEmpty() ? null : tokens);
    }

    public String register(String rawAddress, String ownerEmail) {
        Wallet.validateBitcoinAddress(rawAddress);
        String address = rawAddress.strip();
        Optional<String> existing = registry.ownerOf(address);
        if (existing.isPresent()) {
            if (existing.get().equals(ownerEmail)) {
                return address;
            }
            throw new WalletException(WalletError.CONFLICT);
        }
        registry.register(address, ownerEmail);
        return address;
    }

    public List<String> addresses(String ownerEmail) {
        return registry.addressesOf(ownerEmail);
    }

    public PortfolioTotal portfolioTotal(String ownerEmail, long timestamp) {
        Wallet.validateTimestamp(timestamp);
        List<String> addresses = registry.addressesOf(ownerEmail);
        long btcUsdt = prices.btcUsdt(timestamp);
        List<Long> amounts = new ArrayList<>();
        for (String address : addresses) {
            amounts.add(amountOrZero(address));
        }
        long amount = Wallet.sumAddressAmounts(amounts);
        return new PortfolioTotal(addresses.size(), amount, Wallet.computeUsdtFromSats(amount, btcUsdt));
    }

    private long amountOrZero(String address) {
        try {
            return blockchain.addressAmountSats(address);
        } catch (WalletException exception) {
            if (exception.error() == WalletError.ADDRESS_NOT_FOUND) {
                return 0;
            }
            throw exception;
        }
    }
}
