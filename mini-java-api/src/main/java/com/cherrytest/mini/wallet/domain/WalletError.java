package com.cherrytest.mini.wallet.domain;

public enum WalletError {
    MCAP_UNAVAILABLE("mcap unavailable"),
    BLOCKCHAIN_UNAVAILABLE("blockchain unavailable"),
    INVALID_ADDRESS("invalid address"),
    INVALID_TIMESTAMP("invalid timestamp"),
    INVALID_RATE("invalid btc usdt rate"),
    ADDRESS_NOT_FOUND("address balance not found"),
    STORAGE_UNAVAILABLE("storage unavailable"),
    CONFLICT("address already registered");

    private final String message;

    WalletError(String message) {
        this.message = message;
    }

    public String message() {
        return message;
    }
}
