use std::sync::Arc;

use axum::{
    extract::{Request, State},
    http::{header, StatusCode},
    middleware::Next,
    response::{IntoResponse, Response},
    Json,
};
use jsonwebtoken::{decode, Algorithm, DecodingKey, Validation};
use reqwest::Client;
use serde::Deserialize;
use tracing::warn;

use crate::api::AppState;

#[derive(Clone)]
pub struct JwtSettings {
    pub decoding_key: DecodingKey,
    pub issuer: String,
    pub audience: String,
}

#[derive(Debug, Deserialize)]
struct AccessClaims {
    email: String,
}

#[derive(Clone)]
pub struct AuthUser {
    pub email: String,
}

impl AuthUser {
    pub fn log_id(&self) -> String {
        crate::owner_log_id(&self.email)
    }
}

#[derive(Deserialize)]
struct KeysResponse {
    keys: Vec<JwkKey>,
}

#[derive(Deserialize)]
struct JwkKey {
    kty: String,
    alg: Option<String>,
    n: Option<String>,
    e: Option<String>,
}

pub async fn load_jwt_settings(
    http: &Client,
    issuer: &str,
    audience: String,
) -> Result<JwtSettings, String> {
    let issuer = issuer.trim().trim_end_matches('/').to_string();
    let url = jwks_url(&issuer)?;
    let response = http
        .get(&url)
        .send()
        .await
        .map_err(|err| format!("failed to fetch JWKS from {url}: {err}"))?;
    if !response.status().is_success() {
        return Err(format!(
            "JWKS endpoint {url} returned {}",
            response.status()
        ));
    }
    let body: KeysResponse = response
        .json()
        .await
        .map_err(|err| format!("failed to parse JWKS from {url}: {err}"))?;
    let key = body
        .keys
        .into_iter()
        .find(|entry| entry.kty == "RSA" && entry.alg.as_deref() == Some("RS256"))
        .ok_or_else(|| format!("JWKS from {url} missing RS256 RSA key"))?;
    let n = key
        .n
        .ok_or_else(|| format!("JWKS from {url} missing modulus"))?;
    let e = key
        .e
        .ok_or_else(|| format!("JWKS from {url} missing exponent"))?;
    let decoding_key = DecodingKey::from_rsa_components(&n, &e)
        .map_err(|err| format!("invalid JWKS RSA components from {url}: {err}"))?;
    Ok(JwtSettings {
        decoding_key,
        issuer,
        audience,
    })
}

fn jwks_url(issuer: &str) -> Result<String, String> {
    if let Ok(url) = std::env::var("OKTA_JWKS_URL") {
        let trimmed = url.trim();
        if !trimmed.is_empty() {
            return Ok(trimmed.to_string());
        }
    }
    Ok(format!("{issuer}/v1/keys"))
}

pub async fn require_jwt(
    State(state): State<Arc<AppState>>,
    mut request: Request,
    next: Next,
) -> Response {
    let token = match bearer_token(request.headers()) {
        Some(t) => t,
        None => return unauthorized(),
    };
    let mut validation = Validation::new(Algorithm::RS256);
    validation.set_audience(&[state.jwt.audience.as_str()]);
    validation.set_issuer(&[state.jwt.issuer.as_str()]);
    let claims = match decode::<AccessClaims>(&token, &state.jwt.decoding_key, &validation) {
        Ok(data) => data.claims,
        Err(err) => {
            warn!(error = %err, "jwt validation failed");
            return unauthorized();
        }
    };
    request.extensions_mut().insert(AuthUser {
        email: claims.email,
    });
    next.run(request).await
}

fn bearer_token(headers: &axum::http::HeaderMap) -> Option<String> {
    let value = headers.get(header::AUTHORIZATION)?.to_str().ok()?;
    let rest = value.strip_prefix("Bearer ")?;
    Some(rest.trim().to_string())
}

fn unauthorized() -> Response {
    (
        StatusCode::UNAUTHORIZED,
        Json(serde_json::json!({ "error": "unauthorized" })),
    )
        .into_response()
}
