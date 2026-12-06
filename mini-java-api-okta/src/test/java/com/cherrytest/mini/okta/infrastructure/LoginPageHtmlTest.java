package com.cherrytest.mini.okta.infrastructure;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class LoginPageHtmlTest {
    @Test
    void rendered_client_identifiers_are_escaped() {
        assertThat(LoginPageHtml.escape("<script>\"'&")).isEqualTo("&lt;script&gt;&quot;&#39;&amp;");
    }
}
