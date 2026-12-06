package com.cherrytest.mini.okta.infrastructure;

import com.cherrytest.mini.okta.application.Interaction;
import com.cherrytest.mini.okta.application.IssuedTokens;
import com.cherrytest.mini.okta.application.OktaService;
import com.cherrytest.mini.okta.application.PublishedKey;
import com.cherrytest.mini.okta.application.UserProfile;
import com.cherrytest.mini.okta.domain.AuthorizeQuery;
import com.cherrytest.mini.okta.domain.LoginForm;
import com.cherrytest.mini.okta.domain.OktaError;
import com.cherrytest.mini.okta.domain.TokenForm;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.JsonPropertyOrder;
import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.SortedMap;
import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
class OktaController {
    static final int BODY_LIMIT_BYTES = 16 * 1024;
    private static final String FORM_CONTENT_TYPE = "application/x-www-form-urlencoded";
    private static final MediaType HTML = MediaType.parseMediaType("text/html; charset=utf-8");
    private static final MediaType PLAIN_TEXT = MediaType.parseMediaType("text/plain; charset=utf-8");
    private static final Set<String> AUTHORIZE_FIELDS = Set.of(
            "client_id",
            "redirect_uri",
            "response_type",
            "state",
            "scope",
            "login_hint",
            "auto_approve",
            "nonce",
            "code_challenge",
            "code_challenge_method");
    private static final Set<String> TOKEN_FIELDS = Set.of(
            "grant_type", "client_id", "client_secret", "code", "redirect_uri", "refresh_token", "email", "code_verifier");
    private static final Set<String> LOGIN_FIELDS = Set.of("flow", "email", "password", "mfa_code", "decision");
    private final OktaService okta;

    OktaController(OktaService okta) {
        this.okta = okta;
    }

    record HealthResponse(String status) {}

    @JsonPropertyOrder({"access_token", "token_type", "expires_in", "refresh_token", "scope", "id_token"})
    @JsonInclude(JsonInclude.Include.NON_NULL)
    record TokenResponse(
            @JsonProperty("access_token") String accessToken,
            @JsonProperty("token_type") String tokenType,
            @JsonProperty("expires_in") long expiresIn,
            @JsonProperty("refresh_token") String refreshToken,
            String scope,
            @JsonProperty("id_token") @Nullable String idToken) {
        static TokenResponse from(IssuedTokens tokens) {
            return new TokenResponse(
                    tokens.accessToken(),
                    tokens.tokenType(),
                    tokens.expiresIn(),
                    tokens.refreshToken(),
                    tokens.scope(),
                    tokens.idToken());
        }
    }

    @JsonPropertyOrder({"sub", "email"})
    record UserInfoResponse(@JsonProperty("sub") String subject, String email) {
        static UserInfoResponse from(UserProfile profile) {
            return new UserInfoResponse(profile.subject(), profile.email());
        }
    }

    @JsonPropertyOrder({"kty", "kid", "alg", "use", "n", "e"})
    record JwkResponse(
            @JsonProperty("kty") String keyType,
            @JsonProperty("kid") String keyIdentifier,
            @JsonProperty("alg") String algorithm,
            String use,
            @JsonProperty("n") String modulus,
            @JsonProperty("e") String exponent) {
        static JwkResponse from(PublishedKey key) {
            return new JwkResponse(
                    key.keyType(), key.keyIdentifier(), key.algorithm(), key.use(), key.modulus(), key.exponent());
        }
    }

    record KeysResponse(List<JwkResponse> keys) {}

    @JsonPropertyOrder({"error", "error_description"})
    record ErrorBody(String error, @JsonProperty("error_description") String errorDescription) {}

    @GetMapping("/health")
    HealthResponse health() {
        return new HealthResponse("ok");
    }

    @GetMapping("/oauth2/default/v1/authorize")
    ResponseEntity<?> authorize(HttpServletRequest request) {
        return render(okta.authorize(authorizeQuery(request.getQueryString())));
    }

    @PostMapping("/oauth2/default/v1/authorize")
    ResponseEntity<?> complete(HttpServletRequest request) {
        List<String> cookies = Collections.list(request.getHeaders(HttpHeaders.COOKIE)).stream()
                .filter(HeaderText::visible)
                .toList();
        return render(okta.complete(loginForm(formBody(request)), cookies));
    }

    @PostMapping("/oauth2/default/v1/token")
    TokenResponse token(HttpServletRequest request) {
        return TokenResponse.from(okta.token(tokenForm(formBody(request))));
    }

    @GetMapping("/oauth2/default/v1/userinfo")
    UserInfoResponse userinfo(HttpServletRequest request) {
        String authorization = request.getHeader(HttpHeaders.AUTHORIZATION);
        return UserInfoResponse.from(
                okta.userinfo(authorization != null && HeaderText.visible(authorization) ? authorization : null));
    }

    @GetMapping("/oauth2/default/v1/keys")
    KeysResponse keys() {
        return new KeysResponse(List.of(JwkResponse.from(okta.publishedKey())));
    }

    @GetMapping("/oauth2/default/.well-known/openid-configuration")
    SortedMap<String, Object> discovery() {
        return okta.discovery();
    }

    @ExceptionHandler(OktaError.class)
    ResponseEntity<ErrorBody> oktaError(OktaError error) {
        return ResponseEntity.status(error.kind().status())
                .body(new ErrorBody(error.kind().code(), error.description()));
    }

    @ExceptionHandler(RequestRejection.class)
    ResponseEntity<String> rejection(RequestRejection rejection) {
        return ResponseEntity.status(rejection.status()).contentType(PLAIN_TEXT).body(rejection.getMessage());
    }

    private static ResponseEntity<?> render(Interaction interaction) {
        return switch (interaction) {
            case Interaction.Redirect redirect -> {
                ResponseEntity.BodyBuilder builder =
                        ResponseEntity.status(HttpStatus.SEE_OTHER).header(HttpHeaders.LOCATION, redirect.location());
                String cookie = redirect.cookie();
                if (cookie != null) {
                    builder.header(HttpHeaders.SET_COOKIE, cookie);
                }
                yield builder.build();
            }
            case Interaction.LoginPage page -> {
                LoginPageHtml.Rendered rendered = LoginPageHtml.render(page);
                ResponseEntity.BodyBuilder builder = ResponseEntity.ok()
                        .contentType(HTML)
                        .header(SecurityHeaders.POLICY_HEADER, rendered.contentSecurityPolicy());
                String cookie = page.cookie();
                if (cookie != null) {
                    builder.header(HttpHeaders.SET_COOKIE, cookie);
                }
                yield builder.body(rendered.html());
            }
        };
    }

    private static byte[] formBody(HttpServletRequest request) {
        String contentType = request.getHeader(HttpHeaders.CONTENT_TYPE);
        if (contentType == null || !HeaderText.visible(contentType) || !contentType.startsWith(FORM_CONTENT_TYPE)) {
            throw new RequestRejection(
                    HttpStatus.UNSUPPORTED_MEDIA_TYPE.value(),
                    "Form requests must have `Content-Type: application/x-www-form-urlencoded`");
        }
        byte[] body;
        try {
            body = request.getInputStream().readNBytes(BODY_LIMIT_BYTES + 1);
        } catch (IOException failure) {
            throw new RequestRejection(
                    HttpStatus.BAD_REQUEST.value(), "Failed to buffer the request body: " + failure.getMessage());
        }
        if (body.length > BODY_LIMIT_BYTES) {
            throw new RequestRejection(
                    HttpStatus.CONTENT_TOO_LARGE.value(), "Failed to buffer the request body: length limit exceeded");
        }
        return body;
    }

    private static AuthorizeQuery authorizeQuery(@Nullable String rawQuery) {
        try {
            UrlEncodedFields fields = UrlEncodedFields.decode(
                    rawQuery == null ? new byte[0] : rawQuery.getBytes(StandardCharsets.ISO_8859_1), AUTHORIZE_FIELDS);
            return new AuthorizeQuery(
                    fields.required("client_id"),
                    fields.required("redirect_uri"),
                    fields.required("response_type"),
                    fields.optional("state"),
                    fields.optional("scope"),
                    fields.optional("login_hint"),
                    fields.optional("auto_approve"),
                    fields.optional("nonce"),
                    fields.optional("code_challenge"),
                    fields.optional("code_challenge_method"));
        } catch (UrlEncodedFields.FieldError failure) {
            throw new RequestRejection(
                    HttpStatus.BAD_REQUEST.value(), "Failed to deserialize query string: " + failure.getMessage());
        }
    }

    private static TokenForm tokenForm(byte[] body) {
        try {
            UrlEncodedFields fields = UrlEncodedFields.decode(body, TOKEN_FIELDS);
            return new TokenForm(
                    fields.required("grant_type"),
                    fields.optional("client_id"),
                    fields.optional("client_secret"),
                    fields.optional("code"),
                    fields.optional("redirect_uri"),
                    fields.optional("refresh_token"),
                    fields.optional("email"),
                    fields.optional("code_verifier"));
        } catch (UrlEncodedFields.FieldError failure) {
            throw formRejection(failure);
        }
    }

    private static LoginForm loginForm(byte[] body) {
        try {
            UrlEncodedFields fields = UrlEncodedFields.decode(body, LOGIN_FIELDS);
            return new LoginForm(
                    fields.required("flow"),
                    fields.optional("email"),
                    fields.optional("password"),
                    fields.optional("mfa_code"),
                    fields.required("decision"));
        } catch (UrlEncodedFields.FieldError failure) {
            throw formRejection(failure);
        }
    }

    private static RequestRejection formRejection(UrlEncodedFields.FieldError failure) {
        return new RequestRejection(
                HttpStatus.UNPROCESSABLE_CONTENT.value(), "Failed to deserialize form body: " + failure.getMessage());
    }
}
