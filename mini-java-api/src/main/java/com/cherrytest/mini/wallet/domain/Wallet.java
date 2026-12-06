package com.cherrytest.mini.wallet.domain;

import java.util.Locale;

public final class Wallet {
    public static final long TIMESTAMP_MIN = 1_577_836_800L;
    public static final long TIMESTAMP_MAX = 2_000_000_000L;
    public static final long DEFAULT_TIMESTAMP = 1_710_000_000L;
    public static final long FEE_BASIS_POINTS = 50L;
    private static final int MINIMUM_ADDRESS_LENGTH = 14;
    private static final int MAXIMUM_ADDRESS_LENGTH = 90;

    private Wallet() {}

    public static String greet(String name) {
        return "hello, " + name;
    }

    public static void validateBitcoinAddress(String address) {
        String trimmed = address.strip();
        if (trimmed.isEmpty()) {
            throw new WalletException(WalletError.INVALID_ADDRESS, "empty address");
        }
        if (trimmed.length() < MINIMUM_ADDRESS_LENGTH || trimmed.length() > MAXIMUM_ADDRESS_LENGTH) {
            throw new WalletException(WalletError.INVALID_ADDRESS, "invalid address length");
        }
        String lower = trimmed.toLowerCase(Locale.ROOT);
        if (!lower.startsWith("bc1") && !lower.startsWith("tb1")) {
            throw new WalletException(WalletError.INVALID_ADDRESS, "unsupported address prefix");
        }
        boolean alphanumeric = trimmed.chars()
                .allMatch(character -> (character >= 'a' && character <= 'z')
                        || (character >= 'A' && character <= 'Z')
                        || (character >= '0' && character <= '9'));
        if (!alphanumeric) {
            throw new WalletException(WalletError.INVALID_ADDRESS, "invalid address characters");
        }
    }

    public static void validateTimestamp(long timestamp) {
        if (timestamp < TIMESTAMP_MIN || timestamp > TIMESTAMP_MAX) {
            throw new WalletException(WalletError.INVALID_TIMESTAMP, "timestamp out of allowed range");
        }
    }

    public static double computeUsdtFromSats(long addressAmountSats, long btcUsdtSatPerUsdt) {
        if (btcUsdtSatPerUsdt == 0) {
            throw new WalletException(WalletError.INVALID_RATE, "invalid btc usdt rate");
        }
        return (double) addressAmountSats / (double) btcUsdtSatPerUsdt;
    }

    public static double computeFeeUsdt(double usdt) {
        return usdt * (double) FEE_BASIS_POINTS / 10_000.0;
    }

    public static double computeNetUsdt(double usdt) {
        return usdt - computeFeeUsdt(usdt);
    }

    public static String ownerLogId(String email) {
        return String.format(Locale.ROOT, "owner:%016x", (long) email.hashCode() * 0x9E3779B97F4A7C15L);
    }
}
