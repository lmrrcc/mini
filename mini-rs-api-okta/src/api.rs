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
use tokio::sync::RwLock;
use utoipa::OpenApi;

use crate::security;

#[derive(Clone)]
pub struct AppState {
    pub config: OktaConfig,
    codes: Arc<RwLock<HashMap<String, AuthCodeRecord>>>,
    refresh_tokens: Arc<RwLock<HashMap<String, RefreshTokenRecord>>>,
}

#[derive(Clone)]
pub struct OktaConfig {
    pub issuer: String,
    pub audience: String,
    pub client_id: String,
    pub client_secret: String,
    pub allowed_email: String,
    pub allowed_redirect_uris: Vec<String>,
    pub enable_test_it_grant: bool,
    pub enable_auto_approve: bool,
    pub access_ttl: Duration,
    pub refresh_ttl: Duration,
    pub jwt_encoding_key: EncodingKey,
    pub jwt_decoding_key: DecodingKey,
    pub jwk: PublishedJwk,
}

#[derive(Debug, thiserror::Error)]
pub enum StartupError {
    #[error("missing required environment variable {name}")]
    MissingEnvironmentVariable { name: String },
    #[error("OKTA_ALLOWED_REDIRECT_URIS must list at least one redirect URI")]
    EmptyRedirectAllowlist,
    #[error("invalid {name}: must be a positive integer number of seconds")]
    InvalidTtl { name: String },
    #[error("invalid OKTA_JWT_RSA_PRIVATE_KEY_PEM: {0}")]
    InvalidConfiguredKey(String),
    #[error("failed to generate RSA signing key: {0}")]
    KeyGeneration(String),
    #[error("failed to prepare RSA signing material: {0}")]
    SigningMaterial(String),
    #[error("missing OKTA_JWT_RSA_PRIVATE_KEY_PEM; set MINI_DEV_EPHEMERAL_JWT=1 for an ephemeral development key")]
    MissingSigningKey,
    #[error("bind {address}: {source}")]
    Bind {
        address: String,
        #[source]
        source: std::io::Error,
    },
    #[error("serve: {0}")]
    Serve(#[source] std::io::Error),
}

#[derive(Clone, Serialize, utoipa::ToSchema)]
pub struct PublishedJwk {
    #[serde(rename = "kty")]
    pub key_type: String,
    #[serde(rename = "kid")]
    pub key_id: String,
    #[serde(rename = "alg")]
    pub algorithm: String,
    #[serde(rename = "use")]
    pub key_usage: String,
    #[serde(rename = "n")]
    pub modulus: String,
    #[serde(rename = "e")]
    pub exponent: String,
}

#[derive(Clone)]
struct AuthCodeRecord {
    client_id: String,
    redirect_uri: String,
    email: String,
    expires_at: u64,
}

#[derive(Clone)]
struct RefreshTokenRecord {
    email: String,
    expires_at: u64,
}

#[derive(Serialize, utoipa::ToSchema)]
struct HealthStatus {
    status: &'static str,
}

#[derive(Deserialize)]
struct AuthorizeQuery {
    client_id: String,
    redirect_uri: String,
    response_type: String,
    state: Option<String>,
    scope: Option<String>,
    login_hint: Option<String>,
    auto_approve: Option<String>,
}

#[derive(Deserialize, utoipa::ToSchema)]
struct TokenRequestForm {
    grant_type: String,
    client_id: Option<String>,
    client_secret: Option<String>,
    code: Option<String>,
    redirect_uri: Option<String>,
    refresh_token: Option<String>,
    email: Option<String>,
}

#[derive(Serialize, utoipa::ToSchema)]
struct IssuedTokens {
    access_token: String,
    token_type: &'static str,
    expires_in: u64,
    refresh_token: String,
    scope: String,
}

#[derive(Serialize, utoipa::ToSchema)]
struct UserProfile {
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
struct JsonWebKeySet {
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
        HealthStatus,
        IssuedTokens,
        UserProfile,
        ErrorBody,
        PublishedJwk,
        JsonWebKeySet
    )),
    info(title = "mini-rs-api-okta", version = "1.0.0")
)]
struct OktaApiDocumentation;

pub fn router() -> Result<Router, StartupError> {
    Ok(router_with_state(build_state()?))
}

pub fn router_with_state(state: AppState) -> Router {
    Router::new()
        .route("/health", get(health))
        .route("/oauth2/default/v1/authorize", get(authorize))
        .route("/oauth2/default/v1/token", post(token))
        .route("/oauth2/default/v1/userinfo", get(userinfo))
        .route("/oauth2/default/v1/keys", get(keys))
        .route("/api-docs/openapi.json", get(openapi_specification))
        .layer(axum::Extension(security::SecurityHeadersConfig::from_env()))
        .layer(middleware::from_fn(security::apply_security_headers))
        .with_state(Arc::new(state))
}

async fn openapi_specification() -> Json<utoipa::openapi::OpenApi> {
    Json(OktaApiDocumentation::openapi())
}

pub fn build_state() -> Result<AppState, StartupError> {
    let access_secs = env_u64("OKTA_ACCESS_TTL_SECS", 3600)?;
    let refresh_secs = env_u64("OKTA_REFRESH_TTL_SECS", 28800)?;
    let (jwt_encoding_key, jwt_decoding_key, jwk) = load_signing_material()?;
    Ok(AppState {
        config: OktaConfig {
            issuer: required_env("OKTA_ISSUER")?,
            audience: required_env("OKTA_AUDIENCE")?,
            client_id: required_env("OKTA_CLIENT_ID")?,
            client_secret: required_env("OKTA_CLIENT_SECRET")?,
            allowed_email: required_env("OKTA_ALLOWED_EMAIL")?,
            allowed_redirect_uris: parse_redirect_allowlist()?,
            enable_test_it_grant: env_flag("OKTA_ENABLE_TEST_IT_GRANT"),
            enable_auto_approve: env_flag("OKTA_ENABLE_AUTO_APPROVE"),
            access_ttl: Duration::from_secs(access_secs),
            refresh_ttl: Duration::from_secs(refresh_secs),
            jwt_encoding_key,
            jwt_decoding_key,
            jwk,
        },
        codes: Arc::new(RwLock::new(HashMap::new())),
        refresh_tokens: Arc::new(RwLock::new(HashMap::new())),
    })
}

fn required_env(name: &str) -> Result<String, StartupError> {
    std::env::var(name).map_err(|_| StartupError::MissingEnvironmentVariable { name: name.into() })
}

fn env_flag(name: &str) -> bool {
    std::env::var(name)
        .ok()
        .map(|value| value == "1" || value.eq_ignore_ascii_case("true"))
        .unwrap_or(false)
}

fn parse_redirect_allowlist() -> Result<Vec<String>, StartupError> {
    let raw = required_env("OKTA_ALLOWED_REDIRECT_URIS")?;
    let entries: Vec<String> = raw
        .split(',')
        .map(str::trim)
        .filter(|entry| !entry.is_empty())
        .map(|entry| entry.trim_end_matches('/').to_string())
        .collect();
    if entries.is_empty() {
        return Err(StartupError::EmptyRedirectAllowlist);
    }
    Ok(entries)
}

fn load_signing_material() -> Result<(EncodingKey, DecodingKey, PublishedJwk), StartupError> {
    if let Ok(pem) = std::env::var("OKTA_JWT_RSA_PRIVATE_KEY_PEM") {
        let private_key = RsaPrivateKey::from_pkcs8_pem(&pem)
            .map_err(|err| StartupError::InvalidConfiguredKey(err.to_string()))?;
        return build_signing_material(&private_key, "configured-rsa");
    }
    if env_flag("MINI_DEV_EPHEMERAL_JWT") {
        let mut rng = OsRng;
        let private_key = RsaPrivateKey::new(&mut rng, 2048)
            .map_err(|err| StartupError::KeyGeneration(err.to_string()))?;
        return build_signing_material(&private_key, "generated-rsa");
    }
    Err(StartupError::MissingSigningKey)
}

fn build_signing_material(
    private_key: &RsaPrivateKey,
    key_id: &str,
) -> Result<(EncodingKey, DecodingKey, PublishedJwk), StartupError> {
    let pem = private_key
        .to_pkcs8_pem(LineEnding::LF)
        .map_err(|err| StartupError::SigningMaterial(err.to_string()))?;
    let encoding_key = EncodingKey::from_rsa_pem(pem.as_bytes())
        .map_err(|err| StartupError::SigningMaterial(err.to_string()))?;
    let decoding_key = DecodingKey::from_rsa_pem(pem.as_bytes())
        .map_err(|err| StartupError::SigningMaterial(err.to_string()))?;
    let public_key = private_key.to_public_key();
    let jwk = PublishedJwk {
        key_type: "RSA".into(),
        key_id: key_id.into(),
        algorithm: "RS256".into(),
        key_usage: "sig".into(),
        modulus: base64_url(&public_key.n().to_bytes_be()),
        exponent: base64_url(&public_key.e().to_bytes_be()),
    };
    Ok((encoding_key, decoding_key, jwk))
}

fn base64_url(bytes: &[u8]) -> String {
    base64::engine::general_purpose::URL_SAFE_NO_PAD.encode(bytes)
}

fn env_u64(name: &str, default: u64) -> Result<u64, StartupError> {
    match std::env::var(name) {
        Ok(raw) => raw
            .trim()
            .parse()
            .map_err(|_| StartupError::InvalidTtl { name: name.into() }),
        Err(_) => Ok(default),
    }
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
    let normalized = redirect_uri.trim().trim_end_matches('/');
    if normalized.is_empty() {
        return Err(ApiError::InvalidRequest("redirect_uri required"));
    }
    if !normalized.starts_with("http://") && !normalized.starts_with("https://") {
        return Err(ApiError::InvalidRequest(
            "redirect_uri must use http or https",
        ));
    }
    if config
        .allowed_redirect_uris
        .iter()
        .any(|allowed| allowed == normalized)
    {
        Ok(())
    } else {
        Err(ApiError::InvalidRequest("redirect_uri not allowed"))
    }
}

#[utoipa::path(
    get,
    path = "/health",
    responses((status = 200, description = "Service health", body = HealthStatus))
)]
async fn health() -> Json<HealthStatus> {
    Json(HealthStatus { status: "ok" })
}

fn subject_log_id(email: &str) -> String {
    use std::hash::{Hash, Hasher};
    let mut hasher = std::collections::hash_map::DefaultHasher::new();
    email.hash(&mut hasher);
    format!("subject:{:016x}", hasher.finish())
}

#[tracing::instrument(skip(state, query))]
async fn authorize(
    State(state): State<Arc<AppState>>,
    Query(query): Query<AuthorizeQuery>,
) -> Result<Redirect, ApiError> {
    if query.response_type != "code" {
        return Err(ApiError::InvalidRequest("response_type must be code"));
    }
    if query.client_id != state.config.client_id {
        return Err(ApiError::InvalidClient);
    }
    validate_redirect_uri(&state.config, &query.redirect_uri)?;
    let email = query
        .login_hint
        .clone()
        .filter(|e| e == &state.config.allowed_email)
        .unwrap_or_else(|| state.config.allowed_email.clone());
    let auto = state.config.enable_auto_approve && query.auto_approve.as_deref() == Some("1");
    if !auto && query.login_hint.as_deref() != Some(state.config.allowed_email.as_str()) {
        return Err(ApiError::InvalidRequest("login required"));
    }
    let code = random_code();
    let expires_at = now_epoch() + 300;
    {
        let mut codes = state.codes.write().await;
        codes.insert(
            code.clone(),
            AuthCodeRecord {
                client_id: query.client_id.clone(),
                redirect_uri: query.redirect_uri.trim().trim_end_matches('/').to_string(),
                email,
                expires_at,
            },
        );
    }
    let redirect_base = query.redirect_uri.trim().trim_end_matches('/');
    let mut location = format!("{}?code={}", redirect_base, urlencoding_single(&code));
    if let Some(st) = &query.state {
        location.push_str(&format!("&state={}", urlencoding_single(st)));
    }
    if let Some(scope) = &query.scope {
        location.push_str(&format!("&scope={}", urlencoding_single(scope)));
    }
    Ok(Redirect::temporary(&location))
}

fn urlencoding_single(value: &str) -> String {
    value
        .bytes()
        .map(|byte| match byte {
            b'A'..=b'Z' | b'a'..=b'z' | b'0'..=b'9' | b'-' | b'_' | b'.' | b'~' => {
                char::from(byte).to_string()
            }
            _ => format!("%{byte:02X}"),
        })
        .collect()
}

#[utoipa::path(
    post,
    path = "/oauth2/default/v1/token",
    responses(
        (status = 200, description = "Token issued", body = IssuedTokens),
        (status = 400, description = "Invalid request", body = ErrorBody),
        (status = 401, description = "Invalid client", body = ErrorBody)
    )
)]
#[tracing::instrument(skip(state, form))]
async fn token(
    State(state): State<Arc<AppState>>,
    Form(form): Form<TokenRequestForm>,
) -> Result<Json<IssuedTokens>, ApiError> {
    match form.grant_type.as_str() {
        "authorization_code" => token_authorization_code(&state, &form).await,
        "refresh_token" => token_refresh(&state, &form).await,
        "test_it" => token_test_it(&state, &form).await,
        _ => Err(ApiError::UnsupportedGrant),
    }
}

async fn token_authorization_code(
    state: &AppState,
    form: &TokenRequestForm,
) -> Result<Json<IssuedTokens>, ApiError> {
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
        if rec.expires_at < now_epoch() {
            return Err(ApiError::InvalidGrant);
        }
        if rec.client_id != client_id
            || rec.redirect_uri != redirect_uri.trim().trim_end_matches('/')
        {
            return Err(ApiError::InvalidGrant);
        }
        rec
    };
    issue_tokens(state, &record.email).await
}

async fn token_refresh(
    state: &AppState,
    form: &TokenRequestForm,
) -> Result<Json<IssuedTokens>, ApiError> {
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

async fn token_test_it(
    state: &AppState,
    form: &TokenRequestForm,
) -> Result<Json<IssuedTokens>, ApiError> {
    if !state.config.enable_test_it_grant {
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

fn constant_time_eq(left: &str, right: &str) -> bool {
    let left = left.as_bytes();
    let right = right.as_bytes();
    if left.len() != right.len() {
        return false;
    }
    let mut difference = 0u8;
    for (a, b) in left.iter().zip(right.iter()) {
        difference |= a ^ b;
    }
    difference == 0
}

fn validate_client(state: &AppState, client_id: &str, client_secret: &str) -> Result<(), ApiError> {
    let id_matches = constant_time_eq(client_id, &state.config.client_id);
    let secret_matches = constant_time_eq(client_secret, &state.config.client_secret);
    if !id_matches || !secret_matches {
        return Err(ApiError::InvalidClient);
    }
    Ok(())
}

async fn issue_tokens(state: &AppState, email: &str) -> Result<Json<IssuedTokens>, ApiError> {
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
    header.kid = Some(state.config.jwk.key_id.clone());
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
    Ok(Json(IssuedTokens {
        access_token,
        token_type: "Bearer",
        expires_in: state.config.access_ttl.as_secs(),
        refresh_token,
        scope: "openid profile email".into(),
    }))
}

#[utoipa::path(
    get,
    path = "/oauth2/default/v1/userinfo",
    responses(
        (status = 200, description = "User profile", body = UserProfile),
        (status = 401, description = "Unauthorized", body = ErrorBody)
    )
)]
#[tracing::instrument(skip(state, headers))]
async fn userinfo(
    State(state): State<Arc<AppState>>,
    headers: HeaderMap,
) -> Result<Json<UserProfile>, ApiError> {
    let email = email_from_bearer(&state, &headers)?;
    Ok(Json(UserProfile {
        sub: format!("user:{email}"),
        email,
    }))
}

#[utoipa::path(
    get,
    path = "/oauth2/default/v1/keys",
    responses((status = 200, description = "JWKS", body = JsonWebKeySet))
)]
async fn keys(State(state): State<Arc<AppState>>) -> Json<JsonWebKeySet> {
    Json(JsonWebKeySet {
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

    fn test_state() -> AppState {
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
        std::env::set_var("OKTA_ENABLE_TEST_IT_GRANT", "1");
        std::env::set_var("MINI_DEV_EPHEMERAL_JWT", "1");
        build_state().expect("test okta state")
    }

    #[tokio::test]
    async fn test_it_grant_issues_token_when_enabled() {
        let state = test_state();
        let form = TokenRequestForm {
            grant_type: "test_it".into(),
            client_id: Some(state.config.client_id.clone()),
            client_secret: Some(state.config.client_secret.clone()),
            code: None,
            redirect_uri: None,
            refresh_token: None,
            email: Some(state.config.allowed_email.clone()),
        };
        let Json(body) = token_test_it(&state, &form).await.expect("token");
        assert!(!body.access_token.is_empty());
        assert!(!body.refresh_token.is_empty());
        assert_eq!(body.expires_in, 3600);
    }

    #[tokio::test]
    async fn refresh_rotates_tokens() {
        let state = test_state();
        let form = TokenRequestForm {
            grant_type: "test_it".into(),
            client_id: Some(state.config.client_id.clone()),
            client_secret: Some(state.config.client_secret.clone()),
            code: None,
            redirect_uri: None,
            refresh_token: None,
            email: Some(state.config.allowed_email.clone()),
        };
        let Json(first) = token_test_it(&state, &form).await.expect("first");
        let refresh_form = TokenRequestForm {
            grant_type: "refresh_token".into(),
            client_id: Some(state.config.client_id.clone()),
            client_secret: Some(state.config.client_secret.clone()),
            code: None,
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
    async fn token_test_it_rejects_bad_client_secret() {
        let state = test_state();
        let form = TokenRequestForm {
            grant_type: "test_it".into(),
            client_id: Some(state.config.client_id.clone()),
            client_secret: Some("wrong-secret".into()),
            code: None,
            redirect_uri: None,
            refresh_token: None,
            email: Some(state.config.allowed_email.clone()),
        };
        let err = token_test_it(&state, &form).await;
        assert!(matches!(err, Err(ApiError::InvalidClient)));
    }

    #[tokio::test]
    async fn token_test_it_rejects_disallowed_email() {
        let state = test_state();
        let form = TokenRequestForm {
            grant_type: "test_it".into(),
            client_id: Some(state.config.client_id.clone()),
            client_secret: Some(state.config.client_secret.clone()),
            code: None,
            redirect_uri: None,
            refresh_token: None,
            email: Some("other@example.com".into()),
        };
        let err = token_test_it(&state, &form).await;
        assert!(matches!(err, Err(ApiError::InvalidRequest(_))));
    }
}
