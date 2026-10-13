package com.cherrytest.mini.okta.domain;

import static com.cherrytest.mini.okta.OktaFixtures.CHALLENGE;
import static com.cherrytest.mini.okta.OktaFixtures.VERIFIER;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

class PkceTest {
    @Test
    void pkce_rfc7636_vector_and_downgrade_rejection() {
        assertThatCode(() -> Pkce.verify(CHALLENGE, VERIFIER)).doesNotThrowAnyException();
        assertThatThrownBy(() -> Pkce.verify(CHALLENGE, null)).isInstanceOf(OktaError.class);
        assertThatThrownBy(() -> Pkce.verify(null, VERIFIER)).isInstanceOf(OktaError.class);
        assertThatThrownBy(() -> Pkce.verify(CHALLENGE, "a".repeat(43))).isInstanceOf(OktaError.class);
        assertThatThrownBy(() -> Pkce.validateRequest(CHALLENGE, "plain")).isInstanceOf(OktaError.class);
        assertThatThrownBy(() -> Pkce.validateRequest(CHALLENGE, null)).isInstanceOf(OktaError.class);
        assertThatThrownBy(() -> Pkce.validateRequest(null, "S256")).isInstanceOf(OktaError.class);
    }
}
