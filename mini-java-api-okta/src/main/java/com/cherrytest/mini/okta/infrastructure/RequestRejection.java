package com.cherrytest.mini.okta.infrastructure;

final class RequestRejection extends RuntimeException {
    private final int status;

    RequestRejection(int status, String message) {
        super(message);
        this.status = status;
    }

    int status() {
        return status;
    }
}
