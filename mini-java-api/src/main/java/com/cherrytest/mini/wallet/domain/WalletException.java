package com.cherrytest.mini.wallet.domain;

public final class WalletException extends RuntimeException {
    private final WalletError error;

    public WalletException(WalletError error, String detail) {
        super(detail);
        this.error = error;
    }

    public WalletException(WalletError error) {
        this(error, error.message());
    }

    public WalletError error() {
        return error;
    }
}
