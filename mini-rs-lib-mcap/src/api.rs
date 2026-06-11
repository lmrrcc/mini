use std::sync::Arc;

use axum::{
    extract::{Query, State},
    http::StatusCode,
    middleware,
    response::{IntoResponse, Response},
    routing::get,
    Extension, Json, Router,
};
use reqwest::Client;
use serde::{Deserialize, Serialize};
use sqlx::postgres::PgPoolOptions;
use sqlx::PgPool;
use tracing::error;
use utoipa::OpenApi;

use crate::config;
use crate::error::StartupError;
use crate::security::{self, SecurityHeadersConfig};
use crate::{TIMESTAMP_MAX_SECONDS, TIMESTAMP_MIN_SECONDS};

const DATABASE_MAX_CONNECTIONS: u32 = 5;
const SATS_PER_BTC: f64 = 100_000_000.0;
const KLINE_CLOSE_PRICE_INDEX: usize = 4;

#[derive(Clone)]
pub struct AppState {
    db: PgPool,
    http: Client,
    binance_api_base: String,
}

#[derive(Serialize, utoipa::ToSchema)]
pub struct HealthStatus {
    pub status: &'static str,
}

#[derive(Serialize, utoipa::ToSchema)]
pub struct BtcUsdtRate {
    pub timestamp: u64,
    pub btc_usdt: u64,
    pub unit: &'static str,
}

#[derive(Debug, Deserialize, utoipa::ToSchema)]
pub struct BtcUsdtRateQuery {
    pub timestamp: u64,
}

#[derive(Serialize, utoipa::ToSchema)]
pub struct ErrorBody {
    pub error: ErrorDetail,
}

#[derive(Serialize, utoipa::ToSchema)]
pub struct ErrorDetail {
    pub code: &'static str,
    pub message: String,
}

#[derive(OpenApi)]
#[openapi(
    paths(health, btc_usdt),
    components(schemas(HealthStatus, BtcUsdtRate, BtcUsdtRateQuery, ErrorBody, ErrorDetail)),
    info(title = "mini-rs-lib-mcap", version = "1.0.0")
)]
struct MarketCapApiDocumentation;

pub async fn router() -> Result<Router, StartupError> {
    let database_url = config::database_url()?;
    let binance_api_base = config::binance_api_base()?;
    let db = PgPoolOptions::new()
        .max_connections(DATABASE_MAX_CONNECTIONS)
        .connect(&database_url)
        .await
        .map_err(|source| {
            error!(error = %source, "database connection failed");
            StartupError::DatabaseConnect(source)
        })?;
    init_schema(&db).await?;
    Ok(router_with_state(AppState {
        db,
        http: Client::new(),
        binance_api_base,
    }))
}

pub fn router_with_state(state: AppState) -> Router {
    let security_config = SecurityHeadersConfig::from_env();
    Router::new()
        .route("/health", get(health))
        .route("/btc/usdt", get(btc_usdt))
        .route("/api-docs/openapi.json", get(openapi_specification))
        .layer(Extension(security_config))
        .layer(middleware::from_fn(security::apply_security_headers))
        .with_state(Arc::new(state))
}

async fn openapi_specification() -> Json<utoipa::openapi::OpenApi> {
    Json(MarketCapApiDocumentation::openapi())
}

#[tracing::instrument(skip(state))]
pub async fn btc_usdt_response(
    state: &AppState,
    timestamp: u64,
) -> Result<BtcUsdtRate, BtcUsdtError> {
    validate_timestamp(timestamp)?;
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
            return Err(BtcUsdtError::InvalidRate());
        }
        None => {
            let fetched = fetch_btc_usdt_from_binance(state, timestamp).await?;
            persist_btc_usdt_rate(&state.db, timestamp, fetched).await?;
            fetched
        }
    };
    Ok(BtcUsdtRate {
        timestamp,
        btc_usdt,
        unit: "sat_usdt",
    })
}

async fn init_schema(pool: &PgPool) -> Result<(), StartupError> {
    sqlx::query(
        "CREATE TABLE IF NOT EXISTS btc_usdt_rate (
            timestamp BIGINT PRIMARY KEY,
            btc_usdt BIGINT NOT NULL
        )",
    )
    .execute(pool)
    .await
    .map_err(|source| {
        error!(error = %source, "failed to create btc_usdt_rate table");
        StartupError::DatabaseConnect(source)
    })?;
    Ok(())
}

#[utoipa::path(
    get,
    path = "/health",
    responses((status = 200, description = "Service health", body = HealthStatus))
)]
async fn health() -> Json<HealthStatus> {
    Json(HealthStatus { status: "ok" })
}

#[utoipa::path(
    get,
    path = "/btc/usdt",
    params(("timestamp" = u64, Query, description = "Unix timestamp in seconds, e.g. 1710000000")),
    responses(
        (status = 200, description = "BTC/USDT rate in satoshi per usdt", body = BtcUsdtRate),
        (status = 422, description = "Invalid timestamp", body = ErrorBody),
        (status = 502, description = "Upstream failure", body = ErrorBody),
        (status = 503, description = "Storage unavailable", body = ErrorBody)
    )
)]
#[tracing::instrument(skip(state))]
async fn btc_usdt(
    State(state): State<Arc<AppState>>,
    Query(query): Query<BtcUsdtRateQuery>,
) -> Result<Json<BtcUsdtRate>, BtcUsdtError> {
    let response = btc_usdt_response(state.as_ref(), query.timestamp).await?;
    Ok(Json(response))
}

#[derive(Debug, Deserialize)]
#[serde(transparent)]
struct KlineRows(Vec<Vec<serde_json::Value>>);

impl KlineRows {
    fn first_close_price(&self) -> Option<&str> {
        self.0
            .first()
            .and_then(|row| row.get(KLINE_CLOSE_PRICE_INDEX))
            .and_then(|value| value.as_str())
    }
}

#[tracing::instrument(skip(state))]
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
        error!(error = %err, timestamp, upstream = "binance", "kline request failed");
        BtcUsdtError::UpstreamUnavailable
    })?;
    if !response.status().is_success() {
        error!(status = %response.status(), timestamp, upstream = "binance", "kline request rejected");
        return Err(BtcUsdtError::UpstreamUnavailable);
    }
    let body: KlineRows = response.json().await.map_err(|err| {
        error!(error = %err, timestamp, upstream = "binance", "kline response parse failed");
        BtcUsdtError::UpstreamUnavailable
    })?;
    let close = body.first_close_price().ok_or_else(|| {
        error!(timestamp, upstream = "binance", "kline response missing close price");
        BtcUsdtError::UpstreamUnavailable
    })?;
    usd_price_to_btc_usdt(close).map_err(|err| {
        error!(error = %err, timestamp, upstream = "binance", "close price conversion failed");
        BtcUsdtError::InvalidRate()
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

#[derive(Debug, PartialEq, Eq, thiserror::Error)]
pub enum PriceConversionError {
    #[error("close price is not a finite positive number")]
    InvalidPrice,
    #[error("converted rate is out of range")]
    RateOutOfRange,
}

pub fn usd_price_to_btc_usdt(usd_price: &str) -> Result<u64, PriceConversionError> {
    let price: f64 = usd_price
        .parse()
        .map_err(|_| PriceConversionError::InvalidPrice)?;
    if !price.is_finite() || price <= 0.0 {
        return Err(PriceConversionError::InvalidPrice);
    }
    let rate = (SATS_PER_BTC / price).round();
    if rate <= 0.0 || rate > u64::MAX as f64 {
        return Err(PriceConversionError::RateOutOfRange);
    }
    Ok(rate as u64)
}

#[derive(Debug, PartialEq, Eq)]
pub enum BtcUsdtError {
    InvalidTimestamp,
    InvalidRate(),
    StorageUnavailable,
    UpstreamUnavailable,
}

fn validate_timestamp(timestamp: u64) -> Result<(), BtcUsdtError> {
    if !(TIMESTAMP_MIN_SECONDS..=TIMESTAMP_MAX_SECONDS).contains(&timestamp) {
        return Err(BtcUsdtError::InvalidTimestamp);
    }
    Ok(())
}

impl BtcUsdtError {
    fn detail(&self) -> ErrorDetail {
        let (code, message) = match self {
            BtcUsdtError::InvalidTimestamp => (
                "invalid_timestamp",
                format!(
                    "timestamp must be between {TIMESTAMP_MIN_SECONDS} and {TIMESTAMP_MAX_SECONDS} unix seconds"
                ),
            ),
            BtcUsdtError::InvalidRate() => {
                ("invalid_rate", "btc usdt rate is invalid".to_string())
            }
            BtcUsdtError::StorageUnavailable => {
                ("storage_unavailable", "rate storage unavailable".to_string())
            }
            BtcUsdtError::UpstreamUnavailable => (
                "upstream_unavailable",
                "rate upstream unavailable".to_string(),
            ),
        };
        ErrorDetail { code, message }
    }
}

impl IntoResponse for BtcUsdtError {
    fn into_response(self) -> Response {
        let status = match self {
            BtcUsdtError::InvalidTimestamp => StatusCode::UNPROCESSABLE_ENTITY,
            BtcUsdtError::InvalidRate() => StatusCode::INTERNAL_SERVER_ERROR,
            BtcUsdtError::StorageUnavailable => StatusCode::SERVICE_UNAVAILABLE,
            BtcUsdtError::UpstreamUnavailable => StatusCode::BAD_GATEWAY,
        };
        let body = ErrorBody {
            error: self.detail(),
        };
        (status, Json(body)).into_response()
    }
}

#[cfg(test)]
mod openapi_tests {
    use super::MarketCapApiDocumentation;
    use utoipa::OpenApi;

    #[test]
    fn openapi_lists_public_paths() {
        let doc = MarketCapApiDocumentation::openapi();
        assert!(doc.paths.paths.contains_key("/health"));
        assert!(doc.paths.paths.contains_key("/btc/usdt"));
    }
}
