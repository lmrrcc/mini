package com.cherrytest.mini.okta.application;

public record PublishedKey(
        String keyType,
        String keyIdentifier,
        String algorithm,
        String use,
        String modulus,
        String exponent) {}
