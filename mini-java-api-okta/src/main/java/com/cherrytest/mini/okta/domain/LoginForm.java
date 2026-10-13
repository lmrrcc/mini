package com.cherrytest.mini.okta.domain;

import org.jspecify.annotations.Nullable;

public record LoginForm(
        String flow,
        @Nullable String email,
        @Nullable String password,
        @Nullable String mfaCode,
        String decision) {
    public @Nullable String secondFactor() {
        return mfaCode == null || mfaCode.isEmpty() ? null : mfaCode;
    }
}
