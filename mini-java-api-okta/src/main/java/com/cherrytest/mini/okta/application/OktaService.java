package com.cherrytest.mini.okta.application;

import com.cherrytest.mini.okta.domain.AuthorizationCode;
import com.cherrytest.mini.okta.domain.AuthorizeQuery;
import com.cherrytest.mini.okta.domain.Digests;
import com.cherrytest.mini.okta.domain.IdentityPolicy;
import com.cherrytest.mini.okta.domain.LoginForm;
import com.cherrytest.mini.okta.domain.OktaError;
import com.cherrytest.mini.okta.domain.PendingAuthorization;
import com.cherrytest.mini.okta.domain.RedirectUri;
import com.cherrytest.mini.okta.domain.RefreshGrant;
import com.cherrytest.mini.okta.domain.TokenForm;
import java.nio.ByteBuffer;
import java.time.Clock;
import java.time.Duration;
import java.util.Collections;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.SortedMap;
import java.util.TreeMap;
import java.util.UUID;
import java.util.random.RandomGenerator;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class OktaService {
    private static final Logger LOG = LoggerFactory.getLogger(OktaService.class);
    private static final int RANDOM_CODE_BYTES = 24;
    private static final int TOKEN_IDENTIFIER_BYTES = 16;
    private static final int SUBJECT_LOG_HEX_DIGITS = 16;
    private static final String PASSWORD_METHOD = "pwd";
    private static final String SECOND_FACTOR_METHOD = "mfa";
    private static final String BEARER_PREFIX = "Bearer ";
    private static final String GRANTED_SCOPE = "openid profile email";
    private static final String CREDENTIALS_REJECTED = "Credentials were not accepted.";
    private final IdentityPolicy policy;
    private final TokenSigner signer;
    private final Clock clock;
    private final RandomGenerator random;
    private final Map<String, AuthorizationCode> codes = new HashMap<>();
    private final Map<String, RefreshGrant> refreshGrants = new HashMap<>();
    private final Map<String, PendingAuthorization> authorizations = new HashMap<>();

    public OktaService(IdentityPolicy policy, TokenSigner signer, Clock clock, RandomGenerator random) {
        this.policy = policy;
        this.signer = signer;
        this.clock = clock;
        this.random = random;
    }

    public SortedMap<String, Object> discovery() {
        String issuer = policy.issuer();
        SortedMap<String, Object> document = new TreeMap<>();
        document.put("issuer", issuer);
        document.put("authorization_endpoint", issuer + "/v1/authorize");
        document.put("token_endpoint", issuer + "/v1/token");
        document.put("userinfo_endpoint", issuer + "/v1/userinfo");
        document.put("jwks_uri", issuer + "/v1/keys");
        document.put("response_types_supported", List.of("code"));
        document.put("grant_types_supported", List.of("authorization_code", "refresh_token"));
        document.put("subject_types_supported", List.of("public"));
        document.put("id_token_signing_alg_values_supported", List.of("RS256"));
        document.put("token_endpoint_auth_methods_supported", List.of("client_secret_post"));
        document.put("code_challenge_methods_supported", List.of("S256"));
        document.put("scopes_supported", List.of("openid", "profile", "email"));
        return Collections.unmodifiableSortedMap(document);
    }

    public PublishedKey publishedKey() {
        return signer.publishedKey();
    }

    public Interaction authorize(AuthorizeQuery query) {
        query.validateFor(policy);
        if (policy.interactive()) {
            return start(query);
        }
        boolean autoApproved = policy.autoApprove() && query.requestsAutoApproval();
        if (!autoApproved && !policy.allowedEmail().equals(query.loginHint())) {
            throw OktaError.invalidRequest("login required");
        }
        return new Interaction.Redirect(
                issueAuthorization(query, policy.allowedEmail(), List.of(PASSWORD_METHOD), null), null);
    }

    public Interaction complete(LoginForm form, List<String> cookieHeaders) {
        if (!FlowCookie.validFlow(form.flow())) {
            throw OktaError.invalidGrant();
        }
        String browser = FlowCookie.browser(cookieHeaders, form.flow()).orElseThrow(OktaError::invalidGrant);
        return switch (decide(form, browser)) {
            case Decision.Denied denied -> completed(denial(denied.query()), form.flow());
            case Decision.Rejected rejected -> new Interaction.LoginPage(
                    form.flow(),
                    rejected.query().clientId(),
                    rejected.query().redirectUri(),
                    policy.offersSecondFactor(),
                    CREDENTIALS_REJECTED,
                    null);
            case Decision.Approved approved -> completed(
                    issueAuthorization(
                            approved.query(),
                            policy.allowedEmail(),
                            approved.secondFactor() ? List.of(PASSWORD_METHOD, SECOND_FACTOR_METHOD) : List.of(PASSWORD_METHOD),
                            approved.secondFactor() ? policy.mfaContext() : null),
                    form.flow());
        };
    }

    public IssuedTokens token(TokenForm form) {
        return switch (form.grantType()) {
            case "authorization_code" -> exchangeCode(form);
            case "refresh_token" -> refresh(form);
            case "cherry_test" -> cherryTest(form);
            default -> throw OktaError.unsupportedGrant();
        };
    }

    public UserProfile userinfo(@Nullable String authorization) {
        if (authorization == null || !authorization.startsWith(BEARER_PREFIX)) {
            throw OktaError.unauthorized();
        }
        String email;
        try {
            email = signer.verifiedEmail(
                    authorization.substring(BEARER_PREFIX.length()), policy.issuer(), policy.audience(), now());
        } catch (TokenSigner.VerificationFailure failure) {
            LOG.atWarn().addKeyValue("error", failure.getMessage()).log("failed to decode bearer token for userinfo");
            throw OktaError.unauthorized();
        }
        return new UserProfile("user:" + email, email);
    }

    int pendingAuthorizationCount() {
        synchronized (authorizations) {
            return authorizations.size();
        }
    }

    int authorizationCodeCount() {
        synchronized (codes) {
            return codes.size();
        }
    }

    private Interaction start(AuthorizeQuery query) {
        String flow = randomCode();
        String browser = randomCode();
        PendingAuthorization pending = PendingAuthorization.start(query, browser, now());
        Interaction.LoginPage page = new Interaction.LoginPage(
                flow,
                query.clientId(),
                query.redirectUri(),
                policy.offersSecondFactor(),
                null,
                FlowCookie.issued(flow, browser, policy.issuer()));
        synchronized (authorizations) {
            long current = now();
            authorizations.values().removeIf(value -> !value.liveAt(current));
            if (authorizations.size() >= PendingAuthorization.MAXIMUM_PENDING) {
                throw OktaError.invalidRequest("too many pending authorizations");
            }
            authorizations.put(flow, pending);
        }
        return page;
    }

    private Decision decide(LoginForm form, String browser) {
        synchronized (authorizations) {
            PendingAuthorization pending = authorizations.get(form.flow());
            if (pending == null) {
                throw OktaError.invalidGrant();
            }
            if (!pending.usableAt(now())) {
                authorizations.remove(form.flow());
                throw OktaError.invalidGrant();
            }
            if (!pending.boundTo(browser)) {
                throw OktaError.invalidGrant();
            }
            if (form.decision().equals("deny")) {
                authorizations.remove(form.flow());
                return new Decision.Denied(pending.query());
            }
            if (!form.decision().equals("allow")) {
                throw OktaError.invalidRequest("invalid consent decision");
            }
            PendingAuthorization attempted = pending.afterAttempt();
            authorizations.put(form.flow(), attempted);
            String secondFactor = form.secondFactor();
            boolean secondFactorAccepted = secondFactor != null && policy.acceptsSecondFactor(secondFactor);
            if (!policy.acceptsCredentials(form.email(), form.password())
                    || (secondFactor != null && !secondFactorAccepted)) {
                return new Decision.Rejected(attempted.query());
            }
            authorizations.remove(form.flow());
            return new Decision.Approved(attempted.query(), secondFactorAccepted);
        }
    }

    private Interaction.Redirect completed(String location, String flow) {
        return new Interaction.Redirect(location, FlowCookie.cleared(flow, policy.issuer()));
    }

    private static String denial(AuthorizeQuery query) {
        String state = query.state();
        return RedirectUri.parse(query.redirectUri()).withQueryPairs(state == null
                ? List.of(Map.entry("error", "access_denied"))
                : List.of(Map.entry("error", "access_denied"), Map.entry("state", state)));
    }

    private String issueAuthorization(
            AuthorizeQuery query, String email, List<String> methods, @Nullable String context) {
        String code = randomCode();
        long expiresAt = now() + AuthorizationCode.LIFETIME_SECONDS;
        AuthorizationCode record = new AuthorizationCode(
                query.clientId(),
                query.redirectUri(),
                email,
                expiresAt,
                query.nonce(),
                query.codeChallenge(),
                query.scopeOrEmpty(),
                now(),
                methods,
                context);
        synchronized (codes) {
            codes.put(code, record);
        }
        String state = query.state();
        return RedirectUri.parse(query.redirectUri()).withQueryPairs(state == null
                ? List.of(Map.entry("code", code))
                : List.of(Map.entry("code", code), Map.entry("state", state)));
    }

    private IssuedTokens exchangeCode(TokenForm form) {
        String clientId = form.authenticate(policy);
        String code = form.code();
        if (code == null) {
            throw OktaError.invalidRequest("code required");
        }
        String redirectUri = form.redirectUri();
        if (redirectUri == null) {
            throw OktaError.invalidRequest("redirect_uri required");
        }
        policy.requireRedirectUri(redirectUri);
        AuthorizationCode record;
        synchronized (codes) {
            record = codes.remove(code);
        }
        if (record == null) {
            throw OktaError.invalidGrant();
        }
        record.redeem(clientId, redirectUri, form.codeVerifier(), now());
        IssuedTokens tokens = issueTokens(record.email()).withScope(record.scope());
        if (!record.grantsIdentity()) {
            return tokens;
        }
        long now = now();
        IdentityClaims claims = new IdentityClaims(
                policy.issuer(),
                "user:" + record.email(),
                record.clientId(),
                plus(now, policy.accessTtl()),
                now,
                record.authTime(),
                record.nonce(),
                record.methods(),
                record.context(),
                record.email(),
                true);
        try {
            return tokens.withIdToken(signer.signIdentity(claims));
        } catch (TokenSigner.SigningFailure failure) {
            throw OktaError.serverError(failure);
        }
    }

    private IssuedTokens refresh(TokenForm form) {
        form.authenticate(policy);
        String token = form.refreshToken();
        if (token == null) {
            throw OktaError.invalidRequest("refresh_token required");
        }
        RefreshGrant grant;
        synchronized (refreshGrants) {
            grant = refreshGrants.remove(token);
        }
        if (grant == null || grant.expiredAt(now())) {
            throw OktaError.invalidGrant();
        }
        return issueTokens(grant.email());
    }

    private IssuedTokens cherryTest(TokenForm form) {
        if (!policy.cherryTestGrant()) {
            throw OktaError.unsupportedGrant();
        }
        form.authenticate(policy);
        String email = form.email();
        if (email == null) {
            throw OktaError.invalidRequest("email required");
        }
        policy.requireAllowedEmail(email);
        return issueTokens(email);
    }

    private IssuedTokens issueTokens(String email) {
        long now = now();
        AccessClaims claims = new AccessClaims(
                policy.issuer(),
                policy.audience(),
                "user:" + email,
                email,
                plus(now, policy.accessTtl()),
                now,
                tokenIdentifier());
        String accessToken;
        try {
            accessToken = signer.signAccess(claims);
        } catch (TokenSigner.SigningFailure failure) {
            LOG.atError()
                    .addKeyValue("error", failure.getMessage())
                    .addKeyValue("subject", subjectLogId(email))
                    .log("failed to encode access token");
            throw OktaError.serverError(failure);
        }
        String refreshToken = randomCode();
        synchronized (refreshGrants) {
            refreshGrants.put(refreshToken, new RefreshGrant(email, plus(now, policy.refreshTtl())));
        }
        return new IssuedTokens(accessToken, "Bearer", policy.accessTtl().toSeconds(), refreshToken, GRANTED_SCOPE, null);
    }

    private long now() {
        return clock.instant().getEpochSecond();
    }

    private static long plus(long epochSecond, Duration lifetime) {
        long seconds = lifetime.toSeconds();
        return epochSecond > Long.MAX_VALUE - seconds ? Long.MAX_VALUE : epochSecond + seconds;
    }

    private String randomCode() {
        byte[] bytes = new byte[RANDOM_CODE_BYTES];
        random.nextBytes(bytes);
        return HexFormat.of().formatHex(bytes);
    }

    private String tokenIdentifier() {
        byte[] bytes = new byte[TOKEN_IDENTIFIER_BYTES];
        random.nextBytes(bytes);
        bytes[6] = (byte) ((bytes[6] & 0x0F) | 0x40);
        bytes[8] = (byte) ((bytes[8] & 0x3F) | 0x80);
        ByteBuffer buffer = ByteBuffer.wrap(bytes);
        return new UUID(buffer.getLong(), buffer.getLong()).toString();
    }

    private static String subjectLogId(String email) {
        return "subject:" + Digests.sha256Hex(email).substring(0, SUBJECT_LOG_HEX_DIGITS);
    }

    private sealed interface Decision {
        record Denied(AuthorizeQuery query) implements Decision {}

        record Rejected(AuthorizeQuery query) implements Decision {}

        record Approved(AuthorizeQuery query, boolean secondFactor) implements Decision {}
    }
}
