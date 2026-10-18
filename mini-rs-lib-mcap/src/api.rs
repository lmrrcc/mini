use std::sync::Arc;

use axum::{
    extract::{Query, State},
    http::StatusCode,
    middleware,
    response::{IntoResponse, Response},
    routing::get,
    Json, Router,
};
use reqwest::Client;
use serde::{Deserialize, Serialize};
use sqlx::postgres::PgPoolOptions;
use sqlx::PgPool;
use tracing::error;
use utoipa::OpenApi;

use crate::config::{self, validate_database_url};
use crate::security;

#[derive(Clone)]
pub struct AppState {
    db: PgPool,
    http: Client,
    binance_api_base: String,
}

#[derive(Serialize, utoipa::ToSchema)]
pub struct HealthResponse {
    pub status: &'static str,
}

#[derive(Serialize, utoipa::ToSchema)]
pub struct BtcUsdtResponse {
    pub timestamp: u64,
    pub btc_usdt: u64,
    pub unit: &'static str,
}

#[derive(Deserialize, utoipa::ToSchema)]
pub struct BtcUsdtQuery {
    pub timestamp: u64,
}

#[derive(Serialize, utoipa::ToSchema)]
pub struct ErrorBody {
    pub error: String,
}

#[derive(OpenApi)]
#[openapi(
    paths(health, btc_usdt),
    components(schemas(HealthResponse, BtcUsdtResponse, BtcUsdtQuery, ErrorBody)),
    info(title = "mini-rs-lib-mcap", version = "1.0.0")
)]
struct ApiDoc;

pub async fn router() -> Result<Router, String> {
    let database_url = config::required_env("DATABASE_URL")?;
    validate_database_url(&database_url)?;
    let binance_api_base = config::binance_api_base()?;
    let db = PgPoolOptions::new()
        .max_connections(5)
        .connect(&database_url)
        .await
        .map_err(|err| {
            error!(error = %err, "database connection failed");
            format!("database connection failed: {err}")
        })?;
    init_schema(&db).await?;
    Ok(router_with_state(AppState {
        db,
        http: Client::new(),
        binance_api_base,
    }))
}

pub fn router_with_state(state: AppState) -> Router {
    Router::new()
        .route("/health", get(health))
        .route("/btc/usdt", get(btc_usdt))
        .route("/api-docs/openapi.json", get(openapi_spec))
        .layer(middleware::from_fn(security::apply_security_headers))
        .with_state(Arc::new(state))
}

pub fn openapi_document() -> utoipa::openapi::OpenApi {
    ApiDoc::openapi()
}

async fn openapi_spec() -> Json<utoipa::openapi::OpenApi> {
    Json(openapi_document())
}

pub async fn btc_usdt_response(
    state: &AppState,
    timestamp: u64,
) -> Result<BtcUsdtResponse, BtcUsdtError> {
    validate_timestamp(timestamp).map_err(|_| BtcUsdtError::InvalidTimestamp)?;
    let row: Option<(i64,)> =
        sqlx::query_as("SELECT btc_usdt FROM btc_usdt_rate WHERE timestamp = $1")
            .bind(timestamp as i64)
            .fetch_optional(&state.db)
            .await
            .map_err(|err| {
                error!(error = %err, timestamp, "failed to load btc usdt rate");
                BtcUsdtError::StorageUnavailable
            })?;
    let btc_usdt = match row.map(|(rate,)| rate as u64) {
        Some(rate) if rate > 0 => rate,
        Some(_) => {
            error!(timestamp, "stored btc usdt rate is zero");
            return Err(BtcUsdtError::InvalidRate);
        }
        None => {
            let fetched = fetch_btc_usdt_from_binance(state, timestamp).await?;
            persist_btc_usdt_rate(&state.db, timestamp, fetched).await?;
            fetched
        }
    };
    Ok(BtcUsdtResponse {
        timestamp,
        btc_usdt,
        unit: "sat_usdt",
    })
}

async fn init_schema(pool: &PgPool) -> Result<(), String> {
    sqlx::query(
        "CREATE TABLE IF NOT EXISTS btc_usdt_rate (
            timestamp BIGINT PRIMARY KEY,
            btc_usdt BIGINT NOT NULL
        )",
    )
    .execute(pool)
    .await
    .map_err(|err| {
        error!(error = %err, "failed to create btc_usdt_rate table");
        format!("failed to create btc_usdt_rate table: {err}")
    })?;
    Ok(())
}

#[utoipa::path(
    get,
    path = "/health",
    responses((status = 200, description = "Service health", body = HealthResponse))
)]
async fn health() -> Json<HealthResponse> {
    Json(HealthResponse { status: "ok" })
}

#[utoipa::path(
    get,
    path = "/btc/usdt",
    params(("timestamp" = u64, Query, description = "Unix timestamp")),
    responses(
        (status = 200, description = "BTC/USDT rate", body = BtcUsdtResponse),
        (status = 400, description = "Invalid timestamp", body = ErrorBody),
        (status = 502, description = "Upstream failure", body = ErrorBody),
        (status = 503, description = "Storage unavailable", body = ErrorBody)
    )
)]
async fn btc_usdt(
    State(state): State<Arc<AppState>>,
    Query(query): Query<BtcUsdtQuery>,
) -> Result<Json<BtcUsdtResponse>, BtcUsdtError> {
    let response = btc_usdt_response(state.as_ref(), query.timestamp).await?;
    Ok(Json(response))
}

async fn fetch_btc_usdt_from_binance(
    state: &AppState,
    timestamp: u64,
) -> Result<u64, BtcUsdtError> {
    let start_ms = timestamp.saturating_mul(1000);
    let url = format!(
        "{}/api/v3/klines?symbol=BTCUSDT&interval=1d&startTime={start_ms}&limit=1",
        state.binance_api_base.trim_end_matches('/')
    );
    let response = state.http.get(url).send().await.map_err(|err| {
        error!(error = %err, timestamp, "binance kline request failed");
        BtcUsdtError::UpstreamUnavailable
    })?;
    if !response.status().is_success() {
        error!(status = %response.status(), timestamp, "binance kline request rejected");
        return Err(BtcUsdtError::UpstreamUnavailable);
    }
    let body: serde_json::Value = response.json().await.map_err(|err| {
        error!(error = %err, timestamp, "binance kline response parse failed");
        BtcUsdtError::UpstreamUnavailable
    })?;
    let close = body
        .as_array()
        .and_then(|rows| rows.first())
        .and_then(|row| row.as_array())
        .and_then(|row| row.get(4))
        .and_then(|value| value.as_str())
        .ok_or_else(|| {
            error!(timestamp, "binance kline response missing close price");
            BtcUsdtError::UpstreamUnavailable
        })?;
    usd_price_to_btc_usdt(close).map_err(|_| {
        error!(timestamp, "binance close price conversion failed");
        BtcUsdtError::InvalidRate
    })
}

async fn persist_btc_usdt_rate(
    pool: &PgPool,
    timestamp: u64,
    btc_usdt: u64,
) -> Result<(), BtcUsdtError> {
    sqlx::query(
        "INSERT INTO btc_usdt_rate (timestamp, btc_usdt) VALUES ($1, $2)
         ON CONFLICT (timestamp) DO UPDATE SET btc_usdt = EXCLUDED.btc_usdt",
    )
    .bind(timestamp as i64)
    .bind(btc_usdt as i64)
    .execute(pool)
    .await
    .map_err(|err| {
        error!(error = %err, timestamp, "failed to persist btc usdt rate");
        BtcUsdtError::StorageUnavailable
    })?;
    Ok(())
}

pub fn usd_price_to_btc_usdt(usd_price: &str) -> Result<u64, &'static str> {
    let price: f64 = usd_price.parse().map_err(|_| "invalid price")?;
    if !price.is_finite() || price <= 0.0 {
        return Err("invalid price");
    }
    let rate = (100_000_000.0 / price).round();
    if rate <= 0.0 || rate > u64::MAX as f64 {
        return Err("invalid price");
    }
    Ok(rate as u64)
}

#[derive(Debug, PartialEq, Eq)]
pub enum BtcUsdtError {
    InvalidTimestamp,
    InvalidRate,
    StorageUnavailable,
    UpstreamUnavailable,
}

fn validate_timestamp(timestamp: u64) -> Result<(), &'static str> {
    if timestamp < crate::TIMESTAMP_MIN || timestamp > crate::TIMESTAMP_MAX {
        return Err("timestamp out of allowed range");
    }
    Ok(())
}

impl BtcUsdtError {
    fn body(&self) -> ErrorBody {
        ErrorBody {
            error: match self {
                BtcUsdtError::InvalidTimestamp => "invalid timestamp",
                BtcUsdtError::InvalidRate => "invalid btc usdt rate",
                BtcUsdtError::StorageUnavailable => "storage unavailable",
                BtcUsdtError::UpstreamUnavailable => "rate upstream unavailable",
            }
            .into(),
        }
    }
}

impl IntoResponse for BtcUsdtError {
    fn into_response(self) -> Response {
        let body = self.body();
        let status = match self {
            BtcUsdtError::InvalidTimestamp => StatusCode::BAD_REQUEST,
            BtcUsdtError::InvalidRate => StatusCode::INTERNAL_SERVER_ERROR,
            BtcUsdtError::StorageUnavailable => StatusCode::SERVICE_UNAVAILABLE,
            BtcUsdtError::UpstreamUnavailable => StatusCode::BAD_GATEWAY,
        };
        (status, Json(body)).into_response()
    }
}

#[cfg(test)]
mod openapi_tests {
    use super::ApiDoc;
    use utoipa::OpenApi;

    #[test]
    fn openapi_lists_public_paths() {
        let doc = ApiDoc::openapi();
        assert!(doc.paths.paths.contains_key("/health"));
        assert!(doc.paths.paths.contains_key("/btc/usdt"));
    }
}
