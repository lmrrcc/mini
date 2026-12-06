package com.cherrytest.mini.wallet.domain;

import org.jspecify.annotations.Nullable;

public record TokenBalance(String tokenId, @Nullable String tokenName, long tokenAmount) {}
