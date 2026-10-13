package com.cherrytest.mini.okta.domain;

public record RefreshGrant(String email, long expiresAt) {
    public boolean expiredAt(long now) {
        return expiresAt < now;
    }
}
