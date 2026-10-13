package com.cherrytest.mini.wallet.domain;

import java.util.List;
import org.jspecify.annotations.Nullable;

public record AddressValue(String address, long addressAmount, double usdt, @Nullable List<TokenBalance> token) {}
