use std::collections::HashMap;
use std::sync::Arc;
use std::time::{Duration, SystemTime, UNIX_EPOCH};

use axum::{
    extract::{Query, State},
    http::{header, HeaderMap, StatusCode},
    middleware,
    response::{IntoResponse, Redirect, Response},
    routing::{get, post},
    Form, Json, Router,
};
use base64::Engine;
use jsonwebtoken::{encode, Algorithm, DecodingKey, EncodingKey, Header};
use rand::rngs::OsRng;
use rsa::pkcs8::{DecodePrivateKey, EncodePrivateKey, LineEnding};
use rsa::traits::PublicKeyParts;
use rsa::RsaPrivateKey;
use serde::{Deserialize, Serialize};
use sha2::{Digest, Sha256};
use tokio::sync::RwLock;
use utoipa::OpenApi;

use crate::security;

mod interactive;

#[derive(Clone)]
pub struct AppState {
    pub config: OktaConfig,
    codes: Arc<RwLock<HashMap<String, AuthCodeRecord>>>,
    refresh_tokens: Arc<RwLock<HashMap<String, RefreshTokenRecord>>>,
    authorizations: Arc<RwLock<HashMap<String, interactive::PendingAuthorization>>>,
}

#[derive(Clone)]
pub struct OktaConfig {
    pub issuer: String,
    pub audience: String,
    pub client_id: String,
    pub client_secret: String,
    pub allowed_email: String,
    pub allowed_redirect_uris: Vec<String>,
    pub enable_cherry_test_grant: bool,
    pub enable_auto_approve: bool,
    pub interactive_password: Option<String>,
    pub mfa_test_code: Option<String>,
    pub mfa_context: String,
    pub access_ttl: Duration,
    pub refresh_ttl: Duration,
    pub jwt_encoding_key: EncodingKey,
    pub jwt_decoding_key: DecodingKey,
    pub jwk: PublishedJwk,
}

#[derive(Clone, Serialize, utoipa::ToSchema)]
pub struct PublishedJwk {
    pub kty: String,
    pub kid: String,
    pub alg: String,
    #[serde(rename = "use")]
    pub key_use: String,
    pub n: String,
    pub e: String,
}

#[derive(Clone)]
struct AuthCodeRecord {
    client_id: String,
    redirect_uri: String,
    email: String,
    expires_at: u64,
    nonce: Option<String>,
    code_challenge: Option<String>,
    scope: String,
    auth_time: u64,
    methods: Vec<String>,
    context: Option<String>,
}

#[derive(Clone)]
struct RefreshTokenRecord {
    email: String,
    expires_at: u64,
}

#[derive(Serialize, utoipa::ToSchema)]
struct HealthResponse {
    status: &'static str,
}

#[derive(Clone, Deserialize)]
struct AuthorizeQuery {
    client_id: String,
    redirect_uri: String,
    response_type: String,
    state: Option<String>,
    scope: Option<String>,
    login_hint: Option<String>,
    auto_approve: Option<String>,
    nonce: Option<String>,
    code_challenge: Option<String>,
    code_challenge_method: Option<String>,
}

#[derive(Deserialize, utoipa::ToSchema)]
struct TokenForm {
    grant_type: String,
    client_id: Option<String>,
    client_secret: Option<String>,
    code: Option<String>,
    redirect_uri: Option<String>,
    refresh_token: Option<String>,
    email: Option<String>,
    code_verifier: Option<String>,
}

#[derive(Serialize, utoipa::ToSchema)]
struct TokenResponse {
    access_token: String,
    token_type: &'static str,
    expires_in: u64,
    refresh_token: String,
    scope: String,
    #[serde(skip_serializing_if = "Option::is_none")]
    id_token: Option<String>,
}

#[derive(Serialize, Deserialize)]
struct IdTokenClaims {
    iss: String,
    sub: String,
    aud: String,
    exp: u64,
    iat: u64,
    auth_time: u64,
    #[serde(skip_serializing_if = "Option::is_none")]
    nonce: Option<String>,
    amr: Vec<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    acr: Option<String>,
    email: String,
    email_verified: bool,
}

#[derive(Serialize, utoipa::ToSchema)]
struct UserInfoResponse {
    sub: String,
    email: String,
}

#[derive(Serialize, Deserialize)]
struct JwtClaims {
    iss: String,
    aud: String,
    sub: String,
    email: String,
    exp: u64,
    iat: u64,
    jti: String,
}

#[derive(Serialize, utoipa::ToSchema)]
struct KeysResponse {
    keys: Vec<PublishedJwk>,
}

#[derive(Serialize, utoipa::ToSchema)]
struct ErrorBody {
    error: String,
    error_description: String,
}

#[derive(OpenApi)]
#[openapi(
    paths(health, token, userinfo, keys),
    components(schemas(
        HealthResponse,
        TokenResponse,
        UserInfoResponse,
        ErrorBody,
        PublishedJwk,
        KeysResponse
    )),
    info(title = "mini-rs-api-okta", version = "1.0.0")
)]
struct ApiDoc;

pub fn router() -> Result<Router, String> {
    Ok(router_with_state(build_state()?))
}

pub fn router_with_state(state: AppState) -> Router {
    Router::new()
        .route("/health", get(health))
        .route(
            "/oauth2/default/v1/authorize",
            get(authorize).post(interactive::complete),
        )
        .route("/oauth2/default/v1/token", post(token))
        .route("/oauth2/default/v1/userinfo", get(userinfo))
        .route("/oauth2/default/v1/keys", get(keys))
        .route(
            "/oauth2/default/.well-known/openid-configuration",
            get(discovery),
        )
        .route("/api-docs/openapi.json", get(openapi_spec))
        .layer(middleware::from_fn(security::apply_security_headers))
        .layer(axum::extract::DefaultBodyLimit::max(16 * 1024))
        .with_state(Arc::new(state))
}

async fn openapi_spec() -> Json<utoipa::openapi::OpenApi> {
    Json(ApiDoc::openapi())
}

pub fn build_state() -> Result<AppState, String> {
    let access_secs = env_u64("OKTA_ACCESS_TTL_SECS", 3600);
    let refresh_secs = env_u64("OKTA_REFRESH_TTL_SECS", 28800);
    let (jwt_encoding_key, jwt_decoding_key, jwk) = load_signing_material()?;
    Ok(AppState {
        config: OktaConfig {
            issuer: required_env("OKTA_ISSUER")?,
            audience: required_env("OKTA_AUDIENCE")?,
            client_id: required_env("OKTA_CLIENT_ID")?,
            client_secret: required_env("OKTA_CLIENT_SECRET")?,
            allowed_email: required_env("OKTA_ALLOWED_EMAIL")?,
            allowed_redirect_uris: parse_redirect_allowlist()?,
            enable_cherry_test_grant: env_flag("OKTA_ENABLE_CHERRY_TEST_GRANT"),
            enable_auto_approve: env_flag("OKTA_ENABLE_AUTO_APPROVE"),
            interactive_password: optional_credential("OKTA_INTERACTIVE_PASSWORD")?,
            mfa_test_code: optional_credential("OKTA_MFA_TEST_CODE")?,
            mfa_context: std::env::var("OKTA_MFA_CONTEXT")
                .unwrap_or_else(|_| "urn:mini:acr:mfa".into()),
            access_ttl: Duration::from_secs(access_secs),
            refresh_ttl: Duration::from_secs(refresh_secs),
            jwt_encoding_key,
            jwt_decoding_key,
            jwk,
        },
        codes: Arc::new(RwLock::new(HashMap::new())),
        refresh_tokens: Arc::new(RwLock::new(HashMap::new())),
        authorizations: Arc::new(RwLock::new(HashMap::new())),
    })
}

fn optional_credential(name: &str) -> Result<Option<String>, String> {
    match std::env::var(name) {
        Ok(value) if (6..=256).contains(&value.len()) && !value.chars().any(char::is_control) => {
            Ok(Some(value))
        }
        Ok(_) => Err(format!("invalid credential configuration for {name}")),
        Err(std::env::VarError::NotPresent) => Ok(None),
        Err(_) => Err(format!("invalid credential configuration for {name}")),
    }
}

fn required_env(name: &str) -> Result<String, String> {
    std::env::var(name).map_err(|_| format!("missing required environment variable {name}"))
}

fn env_flag(name: &str) -> bool {
    std::env::var(name)
        .ok()
        .map(|value| value == "1" || value.eq_ignore_ascii_case("true"))
        .unwrap_or(false)
}

fn parse_redirect_allowlist() -> Result<Vec<String>, String> {
    let raw = required_env("OKTA_ALLOWED_REDIRECT_URIS")?;
    let entries: Vec<String> = raw
        .split(',')
        .map(str::trim)
        .filter(|entry| !entry.is_empty())
        .map(str::to_string)
        .collect();
    if entries.is_empty() {
        return Err("OKTA_ALLOWED_REDIRECT_URIS must list at least one redirect URI".into());
    }
    Ok(entries)
}

fn load_signing_material() -> Result<(EncodingKey, DecodingKey, PublishedJwk), String> {
    if let Ok(pem) = std::env::var("OKTA_JWT_RSA_PRIVATE_KEY_PEM") {
        let private_key = RsaPrivateKey::from_pkcs8_pem(&pem)
            .map_err(|err| format!("invalid OKTA_JWT_RSA_PRIVATE_KEY_PEM: {err}"))?;
        return build_signing_material(&private_key, "configured-rsa");
    }
    if env_flag("MINI_DEV_EPHEMERAL_JWT") {
        let mut rng = OsRng;
        let private_key = RsaPrivateKey::new(&mut rng, 2048)
            .map_err(|err| format!("failed to generate RSA signing key: {err}"))?;
        return build_signing_material(&private_key, "generated-rsa");
    }
    Err(
        "missing OKTA_JWT_RSA_PRIVATE_KEY_PEM; set MINI_DEV_EPHEMERAL_JWT=1 for ephemeral dev key"
            .into(),
    )
}

fn build_signing_material(
    private_key: &RsaPrivateKey,
    kid: &str,
) -> Result<(EncodingKey, DecodingKey, PublishedJwk), String> {
    let pem = private_key
        .to_pkcs8_pem(LineEnding::LF)
        .map_err(|err| format!("failed to encode RSA private key: {err}"))?;
    let encoding_key = EncodingKey::from_rsa_pem(pem.as_bytes())
        .map_err(|err| format!("failed to load RSA encoding key: {err}"))?;
    let public_key = private_key.to_public_key();
    let jwk = PublishedJwk {
        kty: "RSA".into(),
        kid: kid.into(),
        alg: "RS256".into(),
        key_use: "sig".into(),
        n: base64_url(&public_key.n().to_bytes_be()),
        e: base64_url(&public_key.e().to_bytes_be()),
    };
    let decoding_key = DecodingKey::from_rsa_components(&jwk.n, &jwk.e)
        .map_err(|err| format!("failed to load RSA public decoding key: {err}"))?;
    Ok((encoding_key, decoding_key, jwk))
}

fn base64_url(bytes: &[u8]) -> String {
    base64::engine::general_purpose::URL_SAFE_NO_PAD.encode(bytes)
}

fn env_u64(name: &str, default: u64) -> u64 {
    std::env::var(name)
        .ok()
        .and_then(|v| v.parse().ok())
        .unwrap_or(default)
}

fn now_epoch() -> u64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|d| d.as_secs())
        .unwrap_or(0)
}

fn random_code() -> String {
    use rand::Rng;
    let mut rng = rand::thread_rng();
    let bytes: [u8; 24] = rng.gen();
    hex_encode(&bytes)
}

fn hex_encode(bytes: &[u8]) -> String {
    bytes.iter().map(|b| format!("{b:02x}")).collect()
}

fn validate_redirect_uri(config: &OktaConfig, redirect_uri: &str) -> Result<(), ApiError> {
    let uri = url::Url::parse(redirect_uri)
        .map_err(|_| ApiError::InvalidRequest("invalid redirect_uri"))?;
    if !matches!(uri.scheme(), "http" | "https")
        || uri.fragment().is_some()
        || !uri.username().is_empty()
        || uri.password().is_some()
    {
        return Err(ApiError::InvalidRequest("invalid redirect_uri"));
    }
    if config
        .allowed_redirect_uris
        .iter()
        .any(|allowed| allowed == redirect_uri)
    {
        Ok(())
    } else {
        Err(ApiError::InvalidRequest("redirect_uri not allowed"))
    }
}

#[utoipa::path(
    get,
    path = "/health",
    responses((status = 200, description = "Service health", body = HealthResponse))
)]
async fn health() -> Json<HealthResponse> {
    Json(HealthResponse { status: "ok" })
}

fn subject_log_id(email: &str) -> String {
    use std::hash::{Hash, Hasher};
    let mut hasher = std::collections::hash_map::DefaultHasher::new();
    email.hash(&mut hasher);
    format!("subject:{:016x}", hasher.finish())
}

async fn authorize(
    State(state): State<Arc<AppState>>,
    Query(query): Query<AuthorizeQuery>,
) -> Result<Response, ApiError> {
    if query.response_type != "code" {
        return Err(ApiError::InvalidRequest("response_type must be code"));
    }
    if query.client_id != state.config.client_id {
        return Err(ApiError::InvalidClient);
    }
    validate_redirect_uri(&state.config, &query.redirect_uri)?;
    validate_pkce_request(
        query.code_challenge.as_deref(),
        query.code_challenge_method.as_deref(),
    )?;
    if query
        .nonce
        .as_ref()
        .is_some_and(|nonce| nonce.is_empty() || nonce.len() > 512)
        || query
            .state
            .as_ref()
            .is_some_and(|state| state.is_empty() || state.len() > 512)
    {
        return Err(ApiError::InvalidRequest("invalid nonce or state"));
    }
    let scope = query.scope.clone().unwrap_or_default();
    if scope
        .split_whitespace()
        .any(|item| !matches!(item, "openid" | "profile" | "email"))
    {
        return Err(ApiError::InvalidRequest("unsupported scope"));
    }
    if state.config.interactive_password.is_some() {
        return interactive::start(&state, query).await;
    }
    let email = query
        .login_hint
        .clone()
        .filter(|e| e == &state.config.allowed_email)
        .unwrap_or_else(|| state.config.allowed_email.clone());
    let auto = state.config.enable_auto_approve && query.auto_approve.as_deref() == Some("1");
    if !auto && query.login_hint.as_deref() != Some(state.config.allowed_email.as_str()) {
        return Err(ApiError::InvalidRequest("login required"));
    }
    issue_authorization(&state, query, email, vec!["pwd".into()], None)
        .await
        .map(IntoResponse::into_response)
}

async fn issue_authorization(
    state: &AppState,
    query: AuthorizeQuery,
    email: String,
    methods: Vec<String>,
    context: Option<String>,
) -> Result<Redirect, ApiError> {
    let code = random_code();
    let expires_at = now_epoch() + 300;
    {
        let mut codes = state.codes.write().await;
        codes.insert(
            code.clone(),
            AuthCodeRecord {
                client_id: query.client_id.clone(),
                redirect_uri: query.redirect_uri.clone(),
                email,
                expires_at,
                nonce: query.nonce,
                code_challenge: query.code_challenge,
                scope: query.scope.clone().unwrap_or_default(),
                auth_time: now_epoch(),
                methods,
                context,
            },
        );
    }
    let mut location = url::Url::parse(&query.redirect_uri)
        .map_err(|_| ApiError::InvalidRequest("invalid redirect_uri"))?;
    location.query_pairs_mut().append_pair("code", &code);
    if let Some(st) = &query.state {
        location.query_pairs_mut().append_pair("state", st);
    }
    Ok(Redirect::to(location.as_str()))
}

fn validate_pkce_request(challenge: Option<&str>, method: Option<&str>) -> Result<(), ApiError> {
    match (challenge, method) {
        (None, None) => Ok(()),
        (Some(value), Some("S256"))
            if value.len() == 43
                && value
                    .bytes()
                    .all(|b| b.is_ascii_alphanumeric() || b == b'-' || b == b'_') =>
        {
            Ok(())
        }
        _ => Err(ApiError::InvalidRequest("PKCE requires an S256 challenge")),
    }
}

fn verify_pkce(challenge: Option<&str>, verifier: Option<&str>) -> Result<(), ApiError> {
    match (challenge, verifier) {
        (None, None) => Ok(()),
        (Some(expected), Some(value))
            if (43..=128).contains(&value.len())
                && value
                    .bytes()
                    .all(|b| b.is_ascii_alphanumeric() || b"-._~".contains(&b)) =>
        {
            let actual = base64::engine::general_purpose::URL_SAFE_NO_PAD
                .encode(Sha256::digest(value.as_bytes()));
            if actual == expected {
                Ok(())
            } else {
                Err(ApiError::InvalidGrant)
            }
        }
        _ => Err(ApiError::InvalidGrant),
    }
}

async fn discovery(State(state): State<Arc<AppState>>) -> Json<serde_json::Value> {
    let issuer = &state.config.issuer;
    Json(serde_json::json!({
        "issuer": issuer,
        "authorization_endpoint": format!("{issuer}/v1/authorize"),
        "token_endpoint": format!("{issuer}/v1/token"),
        "userinfo_endpoint": format!("{issuer}/v1/userinfo"),
        "jwks_uri": format!("{issuer}/v1/keys"),
        "response_types_supported": ["code"],
        "grant_types_supported": ["authorization_code", "refresh_token"],
        "subject_types_supported": ["public"],
        "id_token_signing_alg_values_supported": ["RS256"],
        "token_endpoint_auth_methods_supported": ["client_secret_post"],
        "code_challenge_methods_supported": ["S256"],
        "scopes_supported": ["openid", "profile", "email"]
    }))
}

#[utoipa::path(
    post,
    path = "/oauth2/default/v1/token",
    responses(
        (status = 200, description = "Token issued", body = TokenResponse),
        (status = 400, description = "Invalid request", body = ErrorBody),
        (status = 401, description = "Invalid client", body = ErrorBody)
    )
)]
async fn token(
    State(state): State<Arc<AppState>>,
    Form(form): Form<TokenForm>,
) -> Result<Json<TokenResponse>, ApiError> {
    match form.grant_type.as_str() {
        "authorization_code" => token_authorization_code(&state, &form).await,
        "refresh_token" => token_refresh(&state, &form).await,
        "cherry_test" => token_cherry_test(&state, &form).await,
        _ => Err(ApiError::UnsupportedGrant),
    }
}

async fn token_authorization_code(
    state: &AppState,
    form: &TokenForm,
) -> Result<Json<TokenResponse>, ApiError> {
    let client_id = form.client_id.as_deref().ok_or(ApiError::InvalidClient)?;
    let client_secret = form
        .client_secret
        .as_deref()
        .ok_or(ApiError::InvalidClient)?;
    validate_client(state, client_id, client_secret)?;
    let code = form
        .code
        .as_deref()
        .ok_or(ApiError::InvalidRequest("code required"))?;
    let redirect_uri = form
        .redirect_uri
        .as_deref()
        .ok_or(ApiError::InvalidRequest("redirect_uri required"))?;
    validate_redirect_uri(&state.config, redirect_uri)?;
    let record = {
        let mut codes = state.codes.write().await;
        let Some(rec) = codes.remove(code) else {
            return Err(ApiError::InvalidGrant);
        };
        if rec.expires_at <= now_epoch() {
            return Err(ApiError::InvalidGrant);
        }
        if rec.client_id != client_id || rec.redirect_uri != redirect_uri {
            return Err(ApiError::InvalidGrant);
        }
        verify_pkce(rec.code_challenge.as_deref(), form.code_verifier.as_deref())?;
        rec
    };
    let Json(mut response) = issue_tokens(state, &record.email).await?;
    response.scope = record.scope.clone();
    if record
        .scope
        .split_whitespace()
        .any(|scope| scope == "openid")
    {
        let now = now_epoch();
        let claims = IdTokenClaims {
            iss: state.config.issuer.clone(),
            sub: format!("user:{}", record.email),
            aud: record.client_id,
            exp: now + state.config.access_ttl.as_secs(),
            iat: now,
            auth_time: record.auth_time,
            nonce: record.nonce,
            amr: record.methods,
            acr: record.context,
            email: record.email,
            email_verified: true,
        };
        let mut header = Header::new(Algorithm::RS256);
        header.kid = Some(state.config.jwk.kid.clone());
        response.id_token = Some(
            encode(&header, &claims, &state.config.jwt_encoding_key)
                .map_err(|_| ApiError::ServerError)?,
        );
    }
    Ok(Json(response))
}

async fn token_refresh(
    state: &AppState,
    form: &TokenForm,
) -> Result<Json<TokenResponse>, ApiError> {
    let client_id = form.client_id.as_deref().ok_or(ApiError::InvalidClient)?;
    let client_secret = form
        .client_secret
        .as_deref()
        .ok_or(ApiError::InvalidClient)?;
    validate_client(state, client_id, client_secret)?;
    let refresh = form
        .refresh_token
        .as_deref()
        .ok_or(ApiError::InvalidRequest("refresh_token required"))?;
    let email = {
        let mut tokens = state.refresh_tokens.write().await;
        let Some(rec) = tokens.get(refresh) else {
            return Err(ApiError::InvalidGrant);
        };
        if rec.expires_at < now_epoch() {
            tokens.remove(refresh);
            return Err(ApiError::InvalidGrant);
        }
        let email = rec.email.clone();
        tokens.remove(refresh);
        email
    };
    issue_tokens(state, &email).await
}

async fn token_cherry_test(
    state: &AppState,
    form: &TokenForm,
) -> Result<Json<TokenResponse>, ApiError> {
    if !state.config.enable_cherry_test_grant {
        return Err(ApiError::UnsupportedGrant);
    }
    let client_id = form.client_id.as_deref().ok_or(ApiError::InvalidClient)?;
    let client_secret = form
        .client_secret
        .as_deref()
        .ok_or(ApiError::InvalidClient)?;
    validate_client(state, client_id, client_secret)?;
    let email = form
        .email
        .as_deref()
        .ok_or(ApiError::InvalidRequest("email required"))?;
    if email != state.config.allowed_email {
        return Err(ApiError::InvalidRequest("email not allowed"));
    }
    issue_tokens(state, email).await
}

fn validate_client(state: &AppState, client_id: &str, client_secret: &str) -> Result<(), ApiError> {
    if client_id != state.config.client_id || client_secret != state.config.client_secret {
        return Err(ApiError::InvalidClient);
    }
    Ok(())
}

async fn issue_tokens(state: &AppState, email: &str) -> Result<Json<TokenResponse>, ApiError> {
    let now = now_epoch();
    let access_expires = now + state.config.access_ttl.as_secs();
    let sub = format!("user:{email}");
    let claims = JwtClaims {
        iss: state.config.issuer.clone(),
        aud: state.config.audience.clone(),
        sub: sub.clone(),
        email: email.to_string(),
        exp: access_expires,
        iat: now,
        jti: uuid::Uuid::new_v4().to_string(),
    };
    let mut header = Header::new(Algorithm::RS256);
    header.kid = Some(state.config.jwk.kid.clone());
    let access_token = encode(&header, &claims, &state.config.jwt_encoding_key).map_err(|err| {
        tracing::error!(error = %err, subject = %subject_log_id(email), "failed to encode access token");
        ApiError::ServerError
    })?;
    let refresh_token = random_code();
    let refresh_expires = now + state.config.refresh_ttl.as_secs();
    {
        let mut tokens = state.refresh_tokens.write().await;
        tokens.insert(
            refresh_token.clone(),
            RefreshTokenRecord {
                email: email.to_string(),
                expires_at: refresh_expires,
            },
        );
    }
    Ok(Json(TokenResponse {
        access_token,
        token_type: "Bearer",
        expires_in: state.config.access_ttl.as_secs(),
        refresh_token,
        scope: "openid profile email".into(),
        id_token: None,
    }))
}

#[utoipa::path(
    get,
    path = "/oauth2/default/v1/userinfo",
    responses(
        (status = 200, description = "User profile", body = UserInfoResponse),
        (status = 401, description = "Unauthorized", body = ErrorBody)
    )
)]
async fn userinfo(
    State(state): State<Arc<AppState>>,
    headers: HeaderMap,
) -> Result<Json<UserInfoResponse>, ApiError> {
    let email = email_from_bearer(&state, &headers)?;
    Ok(Json(UserInfoResponse {
        sub: format!("user:{email}"),
        email,
    }))
}

#[utoipa::path(
    get,
    path = "/oauth2/default/v1/keys",
    responses((status = 200, description = "JWKS", body = KeysResponse))
)]
async fn keys(State(state): State<Arc<AppState>>) -> Json<KeysResponse> {
    Json(KeysResponse {
        keys: vec![state.config.jwk.clone()],
    })
}

fn email_from_bearer(state: &AppState, headers: &HeaderMap) -> Result<String, ApiError> {
    let value = headers
        .get(header::AUTHORIZATION)
        .and_then(|v| v.to_str().ok())
        .ok_or(ApiError::Unauthorized)?;
    let token = value
        .strip_prefix("Bearer ")
        .ok_or(ApiError::Unauthorized)?;
    let mut validation = jsonwebtoken::Validation::new(Algorithm::RS256);
    validation.set_audience(&[state.config.audience.as_str()]);
    validation.set_issuer(&[state.config.issuer.as_str()]);
    let token_data =
        jsonwebtoken::decode::<JwtClaims>(token, &state.config.jwt_decoding_key, &validation)
            .map_err(|err| {
                tracing::warn!(error = %err, "failed to decode bearer token for userinfo");
                ApiError::Unauthorized
            })?;
    Ok(token_data.claims.email)
}

#[derive(Debug)]
enum ApiError {
    InvalidClient,
    InvalidGrant,
    InvalidRequest(&'static str),
    UnsupportedGrant,
    Unauthorized,
    ServerError,
}

impl ApiError {
    fn code(&self) -> (&'static str, StatusCode, String) {
        match self {
            ApiError::InvalidClient => (
                "invalid_client",
                StatusCode::UNAUTHORIZED,
                "invalid client credentials".into(),
            ),
            ApiError::InvalidGrant => (
                "invalid_grant",
                StatusCode::BAD_REQUEST,
                "invalid or expired grant".into(),
            ),
            ApiError::InvalidRequest(msg) => {
                ("invalid_request", StatusCode::BAD_REQUEST, (*msg).into())
            }
            ApiError::UnsupportedGrant => (
                "unsupported_grant_type",
                StatusCode::BAD_REQUEST,
                "unsupported grant_type".into(),
            ),
            ApiError::Unauthorized => (
                "invalid_token",
                StatusCode::UNAUTHORIZED,
                "invalid access token".into(),
            ),
            ApiError::ServerError => (
                "server_error",
                StatusCode::INTERNAL_SERVER_ERROR,
                "token issuance failed".into(),
            ),
        }
    }
}

impl IntoResponse for ApiError {
    fn into_response(self) -> Response {
        let (error, status, description) = self.code();
        (
            status,
            Json(ErrorBody {
                error: error.into(),
                error_description: description,
            }),
        )
            .into_response()
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::sync::Mutex;

    static ENV_LOCK: Mutex<()> = Mutex::new(());

    pub(super) fn test_state() -> AppState {
        let _guard = ENV_LOCK.lock().unwrap_or_else(|e| e.into_inner());
        std::env::set_var("OKTA_ISSUER", "http://127.0.0.1:3100/oauth2/default");
        std::env::set_var("OKTA_AUDIENCE", "mini-rs-api");
        std::env::set_var("OKTA_CLIENT_ID", "mini-test-client");
        std::env::set_var("OKTA_CLIENT_SECRET", "mini-test-secret");
        std::env::set_var("OKTA_ALLOWED_EMAIL", "luca@email.com");
        std::env::set_var(
            "OKTA_ALLOWED_REDIRECT_URIS",
            "http://127.0.0.1:3101/callback,http://localhost:3101/callback",
        );
        std::env::set_var("OKTA_ENABLE_CHERRY_TEST_GRANT", "1");
        std::env::set_var("MINI_DEV_EPHEMERAL_JWT", "1");
        build_state().expect("test okta state")
    }

    #[tokio::test]
    async fn cherry_test_grant_issues_token_when_enabled() {
        let state = test_state();
        let form = TokenForm {
            grant_type: "cherry_test".into(),
            client_id: Some(state.config.client_id.clone()),
            client_secret: Some(state.config.client_secret.clone()),
            code: None,
            code_verifier: None,
            redirect_uri: None,
            refresh_token: None,
            email: Some(state.config.allowed_email.clone()),
        };
        let Json(body) = token_cherry_test(&state, &form).await.expect("token");
        assert!(!body.access_token.is_empty());
        assert!(!body.refresh_token.is_empty());
        assert_eq!(body.expires_in, 3600);
    }

    const VERIFIER: &str = "dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk";
    const CHALLENGE: &str = "E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM";

    async fn oidc_code(state: Arc<AppState>, nonce: &str) -> TokenForm {
        let redirect_uri = state.config.allowed_redirect_uris[0].clone();
        let query = AuthorizeQuery {
            client_id: state.config.client_id.clone(),
            redirect_uri: redirect_uri.clone(),
            response_type: "code".into(),
            state: Some("browser-correlation".into()),
            scope: Some("openid email".into()),
            login_hint: Some(state.config.allowed_email.clone()),
            auto_approve: None,
            nonce: Some(nonce.into()),
            code_challenge: Some(CHALLENGE.into()),
            code_challenge_method: Some("S256".into()),
        };
        let response = authorize(State(state.clone()), Query(query))
            .await
            .unwrap()
            .into_response();
        let location =
            url::Url::parse(response.headers()[header::LOCATION].to_str().unwrap()).unwrap();
        let parameters: HashMap<String, String> = location.query_pairs().into_owned().collect();
        assert_eq!(
            parameters.get("state").map(String::as_str),
            Some("browser-correlation")
        );
        TokenForm {
            grant_type: "authorization_code".into(),
            client_id: Some(state.config.client_id.clone()),
            client_secret: Some(state.config.client_secret.clone()),
            code: parameters.get("code").cloned(),
            redirect_uri: Some(redirect_uri),
            refresh_token: None,
            email: None,
            code_verifier: Some(VERIFIER.into()),
        }
    }

    #[test]
    fn pkce_rfc7636_vector_and_downgrade_rejection() {
        assert!(verify_pkce(Some(CHALLENGE), Some(VERIFIER)).is_ok());
        assert!(verify_pkce(Some(CHALLENGE), None).is_err());
        assert!(verify_pkce(None, Some(VERIFIER)).is_err());
        assert!(verify_pkce(Some(CHALLENGE), Some(&"a".repeat(43))).is_err());
        assert!(validate_pkce_request(Some(CHALLENGE), Some("plain")).is_err());
        assert!(validate_pkce_request(Some(CHALLENGE), None).is_err());
        assert!(validate_pkce_request(None, Some("S256")).is_err());
    }

    #[tokio::test]
    async fn oidc_id_token_binds_nonce_issuer_client_subject_and_authentication_time() {
        let state = Arc::new(test_state());
        let form = oidc_code(state.clone(), "browser-nonce").await;
        let Json(tokens) = token_authorization_code(&state, &form).await.unwrap();
        let mut validation = jsonwebtoken::Validation::new(Algorithm::RS256);
        validation.set_audience(&[&state.config.client_id]);
        validation.set_issuer(&[&state.config.issuer]);
        let claims = jsonwebtoken::decode::<IdTokenClaims>(
            &tokens.id_token.unwrap(),
            &state.config.jwt_decoding_key,
            &validation,
        )
        .unwrap()
        .claims;
        assert_eq!(claims.nonce.as_deref(), Some("browser-nonce"));
        assert_eq!(claims.sub, format!("user:{}", state.config.allowed_email));
        assert_eq!(claims.amr, vec!["pwd"]);
        assert!(claims.auth_time <= claims.iat && claims.iat < claims.exp);
        assert!(matches!(
            token_authorization_code(&state, &form).await,
            Err(ApiError::InvalidGrant)
        ));
    }

    #[tokio::test]
    async fn wrong_verifier_consumes_code_and_cannot_be_replayed() {
        let state = Arc::new(test_state());
        let mut form = oidc_code(state.clone(), "nonce").await;
        form.code_verifier = Some("x".repeat(43));
        assert!(matches!(
            token_authorization_code(&state, &form).await,
            Err(ApiError::InvalidGrant)
        ));
        form.code_verifier = Some(VERIFIER.into());
        assert!(matches!(
            token_authorization_code(&state, &form).await,
            Err(ApiError::InvalidGrant)
        ));
    }

    #[tokio::test]
    async fn codes_expire_at_their_deadline() {
        let state = Arc::new(test_state());
        let form = oidc_code(state.clone(), "nonce").await;
        state
            .codes
            .write()
            .await
            .get_mut(form.code.as_ref().unwrap())
            .unwrap()
            .expires_at = now_epoch();
        assert!(matches!(
            token_authorization_code(&state, &form).await,
            Err(ApiError::InvalidGrant)
        ));
    }

    #[tokio::test]
    async fn code_is_bound_to_the_exact_redirect_uri() {
        let state = Arc::new(test_state());
        let mut form = oidc_code(state.clone(), "nonce").await;
        form.redirect_uri = Some(state.config.allowed_redirect_uris[1].clone());
        assert!(matches!(
            token_authorization_code(&state, &form).await,
            Err(ApiError::InvalidGrant)
        ));
        let configured = &state.config.allowed_redirect_uris[0];
        assert!(validate_redirect_uri(&state.config, &format!("{configured}/")).is_err());
        assert!(validate_redirect_uri(&state.config, &format!(" {configured}")).is_err());
        assert!(validate_redirect_uri(&state.config, &format!("{configured}#fragment")).is_err());
    }

    #[tokio::test]
    async fn discovery_and_jwks_publish_standard_oidc_fields() {
        let state = Arc::new(test_state());
        let Json(document) = discovery(State(state.clone())).await;
        assert_eq!(document["issuer"], state.config.issuer);
        assert_eq!(
            document["code_challenge_methods_supported"],
            serde_json::json!(["S256"])
        );
        let Json(keyset) = keys(State(state)).await;
        let json = serde_json::to_value(keyset).unwrap();
        assert_eq!(json["keys"][0]["use"], "sig");
        assert!(json["keys"][0].get("d").is_none());
        assert!(json["keys"][0].get("key_use").is_none());
    }

    #[tokio::test]
    async fn refresh_rotates_tokens() {
        let state = test_state();
        let form = TokenForm {
            grant_type: "cherry_test".into(),
            client_id: Some(state.config.client_id.clone()),
            client_secret: Some(state.config.client_secret.clone()),
            code: None,
            code_verifier: None,
            redirect_uri: None,
            refresh_token: None,
            email: Some(state.config.allowed_email.clone()),
        };
        let Json(first) = token_cherry_test(&state, &form).await.expect("first");
        let refresh_form = TokenForm {
            grant_type: "refresh_token".into(),
            client_id: Some(state.config.client_id.clone()),
            client_secret: Some(state.config.client_secret.clone()),
            code: None,
            code_verifier: None,
            redirect_uri: None,
            refresh_token: Some(first.refresh_token.clone()),
            email: None,
        };
        let Json(second) = token_refresh(&state, &refresh_form).await.expect("refresh");
        assert_ne!(first.access_token, second.access_token);
        assert_ne!(first.refresh_token, second.refresh_token);
    }

    #[test]
    fn redirect_allowlist_rejects_unknown_uri() {
        let state = test_state();
        let err = validate_redirect_uri(&state.config, "http://evil.example/callback");
        assert!(matches!(err, Err(ApiError::InvalidRequest(_))));
    }

    #[tokio::test]
    async fn userinfo_without_bearer_is_unauthorized() {
        let state = Arc::new(test_state());
        let err = userinfo(State(state), HeaderMap::new()).await;
        assert!(matches!(err, Err(ApiError::Unauthorized)));
    }

    #[tokio::test]
    async fn token_cherry_test_rejects_bad_client_secret() {
        let state = test_state();
        let form = TokenForm {
            grant_type: "cherry_test".into(),
            client_id: Some(state.config.client_id.clone()),
            client_secret: Some("wrong-secret".into()),
            code: None,
            code_verifier: None,
            redirect_uri: None,
            refresh_token: None,
            email: Some(state.config.allowed_email.clone()),
        };
        let err = token_cherry_test(&state, &form).await;
        assert!(matches!(err, Err(ApiError::InvalidClient)));
    }

    #[tokio::test]
    async fn token_cherry_test_rejects_disallowed_email() {
        let state = test_state();
        let form = TokenForm {
            grant_type: "cherry_test".into(),
            client_id: Some(state.config.client_id.clone()),
            client_secret: Some(state.config.client_secret.clone()),
            code: None,
            code_verifier: None,
            redirect_uri: None,
            refresh_token: None,
            email: Some("other@example.com".into()),
        };
        let err = token_cherry_test(&state, &form).await;
        assert!(matches!(err, Err(ApiError::InvalidRequest(_))));
    }
}
