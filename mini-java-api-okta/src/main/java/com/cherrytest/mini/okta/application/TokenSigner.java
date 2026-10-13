package com.cherrytest.mini.okta.application;

public interface TokenSigner {
    String signAccess(AccessClaims claims);

    String signIdentity(IdentityClaims claims);

    String verifiedEmail(String token, String issuer, String audience, long now);

    PublishedKey publishedKey();

    final class SigningFailure extends RuntimeException {
        public SigningFailure(Throwable cause) {
            super(cause);
        }
    }

    final class VerificationFailure extends RuntimeException {
        public VerificationFailure(String message) {
            super(message);
        }

        public VerificationFailure(String message, Throwable cause) {
            super(message, cause);
        }
    }
}
