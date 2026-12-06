package com.cherrytest.mini.okta.application;

public record AccessClaims(
        String issuer,
        String audience,
        String subject,
        String email,
        long expiresAt,
        long issuedAt,
        String tokenIdentifier) {}
