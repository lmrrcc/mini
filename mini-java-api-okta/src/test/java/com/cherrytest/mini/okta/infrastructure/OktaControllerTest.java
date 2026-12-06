package com.cherrytest.mini.okta.infrastructure;

import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.matchesPattern;
import static org.hamcrest.Matchers.startsWith;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.cherrytest.mini.okta.OktaFixtures;
import com.cherrytest.mini.okta.domain.Digests;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class OktaControllerTest {
    private static final String TOKEN = "/oauth2/default/v1/token";
    private static final String FORM = "application/x-www-form-urlencoded";

    @Test
    void discovery_and_jwks_publish_standard_oidc_fields() throws Exception {
        OktaSettings settings = OktaFixtures.settings(Map.of());
        MockMvc mvc = mvc(settings);
        mvc.perform(get("/oauth2/default/.well-known/openid-configuration"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.issuer").value(settings.policy().issuer()))
                .andExpect(jsonPath("$.code_challenge_methods_supported").value(contains("S256")));
        mvc.perform(get("/oauth2/default/v1/keys"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.keys[0].use").value("sig"))
                .andExpect(jsonPath("$.keys[0].d").doesNotExist())
                .andExpect(jsonPath("$.keys[0].key_use").doesNotExist());
    }

    @Test
    void token_response_keeps_the_wire_field_order() throws Exception {
        mvc(OktaFixtures.settings(Map.of()))
                .perform(post(TOKEN)
                        .contentType(FORM)
                        .content("grant_type=cherry_test&client_id=mini-test-client&client_secret=mini-test-secret"
                                + "&email=luca%40email.com"))
                .andExpect(status().isOk())
                .andExpect(header().string("cache-control", "no-store"))
                .andExpect(content().string(matchesPattern("\\{\"access_token\":\"[^\"]+\",\"token_type\":\"Bearer\","
                        + "\"expires_in\":3600,\"refresh_token\":\"[0-9a-f]{48}\",\"scope\":\"openid profile email\"}")));
    }

    @Test
    void oauth_errors_use_the_error_and_description_body() throws Exception {
        mvc(OktaFixtures.settings(Map.of()))
                .perform(post(TOKEN).contentType(FORM).content("grant_type=password"))
                .andExpect(status().isBadRequest())
                .andExpect(content().string(
                        "{\"error\":\"unsupported_grant_type\",\"error_description\":\"unsupported grant_type\"}"));
    }

    @Test
    void form_rejections_match_the_axum_extractor() throws Exception {
        MockMvc mvc = mvc(OktaFixtures.settings(Map.of()));
        mvc.perform(post(TOKEN).contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isUnsupportedMediaType())
                .andExpect(content().string("Form requests must have `Content-Type: application/x-www-form-urlencoded`"));
        mvc.perform(post(TOKEN).contentType(FORM).content("client_id=a"))
                .andExpect(status().isUnprocessableContent())
                .andExpect(content().string("Failed to deserialize form body: missing field `grant_type`"));
        mvc.perform(post(TOKEN).contentType(FORM).content("grant_type=a&grant_type=b"))
                .andExpect(status().isUnprocessableContent())
                .andExpect(content().string("Failed to deserialize form body: duplicate field `grant_type`"));
        mvc.perform(post(TOKEN).contentType(FORM).content("grant_type=" + "a".repeat(OktaController.BODY_LIMIT_BYTES)))
                .andExpect(status().is(413))
                .andExpect(content().string("Failed to buffer the request body: length limit exceeded"));
        mvc.perform(get("/oauth2/default/v1/authorize"))
                .andExpect(status().isBadRequest())
                .andExpect(content().string("Failed to deserialize query string: missing field `client_id`"));
    }

    @Test
    void login_page_keeps_its_own_content_security_policy() throws Exception {
        OktaSettings settings = OktaFixtures.settings(Map.of("OKTA_INTERACTIVE_PASSWORD", UUID.randomUUID().toString()));
        mvc(settings)
                .perform(get("/oauth2/default/v1/authorize")
                        .queryParam("client_id", "mini-test-client")
                        .queryParam("redirect_uri", "http://127.0.0.1:3101/callback")
                        .queryParam("response_type", "code"))
                .andExpect(status().isOk())
                .andExpect(header().stringValues(
                        "content-security-policy",
                        "default-src 'none'; style-src 'sha256-" + Digests.sha256Base64(LoginPageHtml.FORM_STYLE)
                                + "'; base-uri 'none'; frame-ancestors 'none'; form-action 'self' http://127.0.0.1:3101"))
                .andExpect(header().string("set-cookie", startsWith("mini_oidc_")))
                .andExpect(content().string(startsWith("<!doctype html><html lang=\"en\">")));
    }

    private static MockMvc mvc(OktaSettings settings) {
        OktaController controller = new OktaController(
                OktaFixtures.service(settings, new OktaFixtures.MutableClock(OktaFixtures.START)));
        return MockMvcBuilders.standaloneSetup(controller).addFilters(new SecurityHeaders(false)).build();
    }
}
