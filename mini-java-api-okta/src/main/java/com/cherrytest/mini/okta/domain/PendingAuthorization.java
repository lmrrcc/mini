package com.cherrytest.mini.okta.domain;

public record PendingAuthorization(AuthorizeQuery query, String browserHash, long expiresAt, int attempts) {
    public static final long LIFETIME_SECONDS = 300;
    public static final int MAXIMUM_ATTEMPTS = 5;
    public static final int MAXIMUM_PENDING = 1024;

    public static PendingAuthorization start(AuthorizeQuery query, String browser, long now) {
        return new PendingAuthorization(query, Digests.sha256Hex(browser), now + LIFETIME_SECONDS, 0);
    }

    public boolean liveAt(long now) {
        return expiresAt > now;
    }

    public boolean usableAt(long now) {
        return liveAt(now) && attempts < MAXIMUM_ATTEMPTS;
    }

    public boolean boundTo(String browser) {
        return browserHash.equals(Digests.sha256Hex(browser));
    }

    public PendingAuthorization afterAttempt() {
        return new PendingAuthorization(query, browserHash, expiresAt, attempts + 1);
    }
}
