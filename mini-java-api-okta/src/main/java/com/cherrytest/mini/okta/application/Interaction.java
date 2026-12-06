package com.cherrytest.mini.okta.application;

import org.jspecify.annotations.Nullable;

public sealed interface Interaction {
    record Redirect(String location, @Nullable String cookie) implements Interaction {}

    record LoginPage(
            String flow,
            String clientId,
            String redirectUri,
            boolean secondFactor,
            @Nullable String error,
            @Nullable String cookie) implements Interaction {}
}
