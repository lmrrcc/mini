use axum::http::StatusCode;
use axum::response::{IntoResponse, Response};
use axum::Json;
use serde::Serialize;

#[derive(Debug, thiserror::Error)]
pub enum ConfigError {
    #[error("missing required environment variable {name}")]
    MissingEnvironmentVariable { name: String },
    #[error("{name} must not be empty")]
    EmptyServiceUrl { name: String },
    #[error("{name} must use https when MINI_REQUIRE_HTTPS_UPSTREAM=1")]
    InsecureServiceUrl { name: String },
    #[error("DATABASE_URL must include sslmode=require when MINI_REQUIRE_DB_TLS=1")]
    DatabaseTlsRequired,
}

#[derive(Debug, thiserror::Error)]
pub enum StartupError {
    #[error("configuration: {0}")]
    Configuration(#[from] ConfigError),
    #[error("bind {address}: {source}")]
    Bind {
        address: String,
        #[source]
        source: std::io::Error,
    },
    #[error("serve: {0}")]
    Serve(#[source] std::io::Error),
    #[error("database connect: {0}")]
    DatabaseConnect(#[source] sqlx::Error),
    #[error("jwks: {0}")]
    Jwks(#[from] JwksError),
}

#[derive(Debug, thiserror::Error)]
pub enum JwksError {
    #[error("failed to fetch JWKS from {url}: {source}")]
    Fetch {
        url: String,
        #[source]
        source: reqwest::Error,
    },
    #[error("JWKS endpoint {url} returned {status}")]
    UpstreamStatus { url: String, status: StatusCode },
    #[error("failed to parse JWKS from {url}: {source}")]
    Parse {
        url: String,
        #[source]
        source: reqwest::Error,
    },
    #[error("JWKS from {url} missing RS256 RSA key")]
    MissingKey { url: String },
    #[error("JWKS from {url} missing modulus")]
    MissingModulus { url: String },
    #[error("JWKS from {url} missing exponent")]
    MissingExponent { url: String },
    #[error("invalid JWKS RSA components from {url}: {source}")]
    InvalidComponents {
        url: String,
        #[source]
        source: jsonwebtoken::errors::Error,
    },
}

#[derive(Debug, Serialize, utoipa::ToSchema)]
pub struct ErrorBody {
    pub error: ErrorDetail,
}

#[derive(Debug, Serialize, utoipa::ToSchema)]
pub struct ErrorDetail {
    pub code: &'static str,
    pub message: String,
}

#[derive(Debug, thiserror::Error)]
pub enum ApiError {
    #[error("{message}")]
    Validation {
        code: &'static str,
        message: String,
    },
    #[error("registered bitcoin address not found")]
    NotFound,
    #[error("bitcoin address already registered")]
    Conflict,
    #[error("upstream {upstream} unavailable")]
    UpstreamUnavailable { upstream: &'static str },
    #[error("internal error")]
    Internal,
}

impl ApiError {
    pub fn validation(code: &'static str, message: impl Into<String>) -> Self {
        Self::Validation {
            code,
            message: message.into(),
        }
    }
    fn status(&self) -> StatusCode {
        match self {
            Self::Validation { .. } => StatusCode::UNPROCESSABLE_ENTITY,
            Self::NotFound => StatusCode::NOT_FOUND,
            Self::Conflict => StatusCode::CONFLICT,
            Self::UpstreamUnavailable { .. } => StatusCode::SERVICE_UNAVAILABLE,
            Self::Internal => StatusCode::INTERNAL_SERVER_ERROR,
        }
    }
    fn code(&self) -> &'static str {
        match self {
            Self::Validation { code, .. } => code,
            Self::NotFound => "address_not_found",
            Self::Conflict => "address_conflict",
            Self::UpstreamUnavailable { .. } => "upstream_unavailable",
            Self::Internal => "internal_error",
        }
    }
}

impl IntoResponse for ApiError {
    fn into_response(self) -> Response {
        let body = ErrorBody {
            error: ErrorDetail {
                code: self.code(),
                message: self.to_string(),
            },
        };
        (self.status(), Json(body)).into_response()
    }
}
