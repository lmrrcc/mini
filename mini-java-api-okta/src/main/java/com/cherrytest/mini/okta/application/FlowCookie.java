package com.cherrytest.mini.okta.application;

import com.cherrytest.mini.okta.domain.OktaError;
import com.cherrytest.mini.okta.domain.PendingAuthorization;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;

final class FlowCookie {
    private static final String PREFIX = "mini_oidc_";
    private static final int MAXIMUM_FLOW_LENGTH = 128;

    private FlowCookie() {}

    static boolean validFlow(String flow) {
        return !flow.isEmpty()
                && flow.length() <= MAXIMUM_FLOW_LENGTH
                && flow.chars().allMatch(character -> (character >= '0' && character <= '9')
                        || (character >= 'A' && character <= 'Z')
                        || (character >= 'a' && character <= 'z')
                        || character == '-'
                        || character == '_');
    }

    static String issued(String flow, String browser, String issuer) {
        return cookie(flow, browser, issuer, PendingAuthorization.LIFETIME_SECONDS);
    }

    static String cleared(String flow, String issuer) {
        return cookie(flow, "", issuer, 0);
    }

    static Optional<String> browser(List<String> cookieHeaders, String flow) {
        String name = PREFIX + flow + "=";
        List<String> matches = cookieHeaders.stream()
                .flatMap(header -> Arrays.stream(header.split(";", -1)))
                .map(String::strip)
                .filter(item -> item.startsWith(name))
                .map(item -> item.substring(name.length()))
                .limit(2)
                .toList();
        return matches.size() == 1 && validFlow(matches.getFirst()) ? Optional.of(matches.getFirst()) : Optional.empty();
    }

    private static String cookie(String flow, String value, String issuer, long seconds) {
        if (!validFlow(flow)) {
            throw OktaError.serverError();
        }
        String secure = issuer.startsWith("https://") ? "; Secure" : "";
        return PREFIX + flow + "=" + value + "; Path=/oauth2/default/v1/authorize; HttpOnly; SameSite=Lax; Max-Age="
                + seconds + secure;
    }
}
