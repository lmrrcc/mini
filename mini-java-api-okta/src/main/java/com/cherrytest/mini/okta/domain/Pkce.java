package com.cherrytest.mini.okta.domain;

import org.jspecify.annotations.Nullable;

public final class Pkce {
    private static final int CHALLENGE_LENGTH = 43;
    private static final int MINIMUM_VERIFIER_LENGTH = 43;
    private static final int MAXIMUM_VERIFIER_LENGTH = 128;

    private Pkce() {}

    public static void validateRequest(@Nullable String challenge, @Nullable String method) {
        if (challenge == null && method == null) {
            return;
        }
        boolean acceptable = challenge != null
                && "S256".equals(method)
                && challenge.length() == CHALLENGE_LENGTH
                && challenge.chars().allMatch(Pkce::challengeCharacter);
        if (!acceptable) {
            throw OktaError.invalidRequest("PKCE requires an S256 challenge");
        }
    }

    public static void verify(@Nullable String challenge, @Nullable String verifier) {
        if (challenge == null && verifier == null) {
            return;
        }
        if (challenge == null
                || verifier == null
                || !wellFormedVerifier(verifier)
                || !Digests.sha256Base64Url(verifier).equals(challenge)) {
            throw OktaError.invalidGrant();
        }
    }

    private static boolean wellFormedVerifier(String verifier) {
        return verifier.length() >= MINIMUM_VERIFIER_LENGTH
                && verifier.length() <= MAXIMUM_VERIFIER_LENGTH
                && verifier.chars().allMatch(Pkce::verifierCharacter);
    }

    private static boolean challengeCharacter(int character) {
        return asciiAlphanumeric(character) || character == '-' || character == '_';
    }

    private static boolean verifierCharacter(int character) {
        return asciiAlphanumeric(character) || "-._~".indexOf(character) >= 0;
    }

    static boolean asciiAlphanumeric(int character) {
        return (character >= '0' && character <= '9')
                || (character >= 'A' && character <= 'Z')
                || (character >= 'a' && character <= 'z');
    }
}
