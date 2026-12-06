package com.cherrytest.mini.okta.infrastructure;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpServletResponseWrapper;
import java.io.IOException;
import org.springframework.web.filter.OncePerRequestFilter;

final class SecurityHeaders extends OncePerRequestFilter {
    static final String POLICY_HEADER = "content-security-policy";
    static final String DEFAULT_POLICY = "default-src 'none'; frame-ancestors 'none'; base-uri 'none'";
    private final boolean https;

    SecurityHeaders(boolean https) {
        this.https = https;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        response.setHeader("cache-control", "no-store");
        response.setHeader("pragma", "no-cache");
        response.setHeader("x-content-type-options", "nosniff");
        response.setHeader("x-frame-options", "DENY");
        response.setHeader("referrer-policy", "no-referrer");
        response.setHeader(POLICY_HEADER, DEFAULT_POLICY);
        if (https) {
            response.setHeader("strict-transport-security", "max-age=31536000; includeSubDomains");
        }
        chain.doFilter(request, new HandlerPolicyWins(response));
    }

    private static final class HandlerPolicyWins extends HttpServletResponseWrapper {
        HandlerPolicyWins(HttpServletResponse response) {
            super(response);
        }

        @Override
        public void addHeader(String name, String value) {
            if (POLICY_HEADER.equalsIgnoreCase(name)) {
                setHeader(name, value);
            } else {
                super.addHeader(name, value);
            }
        }
    }
}
