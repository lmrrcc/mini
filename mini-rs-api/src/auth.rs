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
use crate::error::JwksError;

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
struct JsonWebKeySet {
    keys: Vec<JsonWebKey>,
}

#[derive(Deserialize)]
struct JsonWebKey {
    #[serde(rename = "kty")]
    key_type: String,
    #[serde(rename = "alg")]
    algorithm: Option<String>,
    #[serde(rename = "n")]
    modulus: Option<String>,
    #[serde(rename = "e")]
    exponent: Option<String>,
}

#[tracing::instrument(skip(http, audience))]
pub async fn load_jwt_settings(
    http: &Client,
    issuer: &str,
    audience: String,
) -> Result<JwtSettings, JwksError> {
    let issuer = issuer.trim().trim_end_matches('/').to_string();
    let url = jwks_url(&issuer);
    let response = http.get(&url).send().await.map_err(|source| {
        warn!(error = %source, %url, "jwks fetch failed");
        JwksError::Fetch {
            url: url.clone(),
            source,
        }
    })?;
    if !response.status().is_success() {
        warn!(%url, status = %response.status(), "jwks endpoint returned error status");
        return Err(JwksError::UpstreamStatus {
            url,
            status: response.status(),
        });
    }
    let body: JsonWebKeySet = response.json().await.map_err(|source| {
        warn!(error = %source, %url, "jwks parse failed");
        JwksError::Parse {
            url: url.clone(),
            source,
        }
    })?;
    let key = body
        .keys
        .into_iter()
        .find(|entry| entry.key_type == "RSA" && entry.algorithm.as_deref() == Some("RS256"))
        .ok_or_else(|| JwksError::MissingKey { url: url.clone() })?;
    let modulus = key
        .modulus
        .ok_or_else(|| JwksError::MissingModulus { url: url.clone() })?;
    let exponent = key
        .exponent
        .ok_or_else(|| JwksError::MissingExponent { url: url.clone() })?;
    let decoding_key =
        DecodingKey::from_rsa_components(&modulus, &exponent).map_err(|source| {
            JwksError::InvalidComponents {
                url: url.clone(),
                source,
            }
        })?;
    Ok(JwtSettings {
        decoding_key,
        issuer,
        audience,
    })
}

fn jwks_url(issuer: &str) -> String {
    if let Ok(url) = std::env::var("OKTA_JWKS_URL") {
        let trimmed = url.trim();
        if !trimmed.is_empty() {
            return trimmed.to_string();
        }
    }
    format!("{issuer}/v1/keys")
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
        Json(serde_json::json!({ "error": { "code": "unauthorized", "message": "missing or invalid bearer token" } })),
    )
        .into_response()
}
