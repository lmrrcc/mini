package com.cherrytest.mini.prices.adapter;

final class AdapterFailure extends RuntimeException {
    AdapterFailure(String message) {
        super(message);
    }

    AdapterFailure(String message, Throwable cause) {
        super(message, cause);
    }
}
