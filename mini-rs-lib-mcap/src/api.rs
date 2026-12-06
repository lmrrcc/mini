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

#[derive(Serialize, utoipa::ToSchema)]
pub struct EthUsdtResponse {
    pub timestamp: u64,
    pub eth_usdt: u64,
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

#[derive(Clone, Copy)]
struct Pair {
    symbol: &'static str,
    key: &'static str,
    units_per_coin: f64,
    invalid_rate: &'static str,
}

const BTC_USDT: Pair = Pair {
    symbol: "BTCUSDT",
    key: "btc_usdt",
    units_per_coin: 100_000_000.0,
    invalid_rate: "invalid btc usdt rate",
};

const ETH_USDT: Pair = Pair {
    symbol: "ETHUSDT",
    key: "eth_usdt",
    units_per_coin: 1_000_000_000.0,
    invalid_rate: "invalid eth usdt rate",
};

#[derive(OpenApi)]
#[openapi(
    paths(health, btc_usdt, eth_usdt),
    components(schemas(
        HealthResponse,
        BtcUsdtResponse,
        EthUsdtResponse,
        BtcUsdtQuery,
        ErrorBody
    )),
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
        .route("/eth/usdt", get(eth_usdt))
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
) -> Result<BtcUsdtResponse, RateError> {
    Ok(BtcUsdtResponse {
        timestamp,
        btc_usdt: rate(state, BTC_USDT, timestamp).await?,
        unit: "sat_usdt",
    })
}

pub async fn eth_usdt_response(
    state: &AppState,
    timestamp: u64,
) -> Result<EthUsdtResponse, RateError> {
    Ok(EthUsdtResponse {
        timestamp,
        eth_usdt: rate(state, ETH_USDT, timestamp).await?,
        unit: "gwei_usdt",
    })
}

async fn rate(state: &AppState, pair: Pair, timestamp: u64) -> Result<u64, RateError> {
    validate_timestamp(timestamp).map_err(|_| RateError::InvalidTimestamp)?;
    let select = format!(
        "SELECT {key} FROM {key}_rate WHERE timestamp = $1",
        key = pair.key
    );
    let row: Option<(i64,)> = sqlx::query_as(&select)
        .bind(timestamp as i64)
        .fetch_optional(&state.db)
        .await
        .map_err(|err| {
            error!(error = %err, timestamp, pair = pair.key, "failed to load rate");
            RateError::StorageUnavailable
        })?;
    match row.map(|(rate,)| rate as u64) {
        Some(rate) if rate > 0 => Ok(rate),
        Some(_) => {
            error!(timestamp, pair = pair.key, "stored rate is zero");
            Err(RateError::InvalidRate(pair.invalid_rate))
        }
        None => {
            let fetched = fetch_rate_from_binance(state, pair, timestamp).await?;
            persist_rate(&state.db, pair, timestamp, fetched).await?;
            Ok(fetched)
        }
    }
}

async fn init_schema(pool: &PgPool) -> Result<(), String> {
    for pair in [BTC_USDT, ETH_USDT] {
        let create = format!(
            "CREATE TABLE IF NOT EXISTS {key}_rate (
                timestamp BIGINT PRIMARY KEY,
                {key} BIGINT NOT NULL
            )",
            key = pair.key
        );
        sqlx::query(&create).execute(pool).await.map_err(|err| {
            error!(error = %err, pair = pair.key, "failed to create rate table");
            format!("failed to create {}_rate table: {err}", pair.key)
        })?;
    }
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
) -> Result<Json<BtcUsdtResponse>, RateError> {
    let response = btc_usdt_response(state.as_ref(), query.timestamp).await?;
    Ok(Json(response))
}

#[utoipa::path(
    get,
    path = "/eth/usdt",
    params(("timestamp" = u64, Query, description = "Unix timestamp")),
    responses(
        (status = 200, description = "ETH/USDT rate", body = EthUsdtResponse),
        (status = 400, description = "Invalid timestamp", body = ErrorBody),
        (status = 502, description = "Upstream failure", body = ErrorBody),
        (status = 503, description = "Storage unavailable", body = ErrorBody)
    )
)]
async fn eth_usdt(
    State(state): State<Arc<AppState>>,
    Query(query): Query<BtcUsdtQuery>,
) -> Result<Json<EthUsdtResponse>, RateError> {
    let response = eth_usdt_response(state.as_ref(), query.timestamp).await?;
    Ok(Json(response))
}

async fn fetch_rate_from_binance(
    state: &AppState,
    pair: Pair,
    timestamp: u64,
) -> Result<u64, RateError> {
    let start_ms = timestamp.saturating_mul(1000);
    let url = format!(
        "{}/api/v3/klines?symbol={}&interval=1d&startTime={start_ms}&limit=1",
        state.binance_api_base.trim_end_matches('/'),
        pair.symbol
    );
    let response = state.http.get(url).send().await.map_err(|err| {
        error!(error = %err, timestamp, "binance kline request failed");
        RateError::UpstreamUnavailable
    })?;
    if !response.status().is_success() {
        error!(status = %response.status(), timestamp, "binance kline request rejected");
        return Err(RateError::UpstreamUnavailable);
    }
    let body: serde_json::Value = response.json().await.map_err(|err| {
        error!(error = %err, timestamp, "binance kline response parse failed");
        RateError::UpstreamUnavailable
    })?;
    let close = body
        .as_array()
        .and_then(|rows| rows.first())
        .and_then(|row| row.as_array())
        .and_then(|row| row.get(4))
        .and_then(|value| value.as_str())
        .ok_or_else(|| {
            error!(timestamp, "binance kline response missing close price");
            RateError::UpstreamUnavailable
        })?;
    usd_price_to_rate(close, pair.units_per_coin).map_err(|_| {
        error!(timestamp, pair = pair.key, "binance close price conversion failed");
        RateError::InvalidRate(pair.invalid_rate)
    })
}

async fn persist_rate(
    pool: &PgPool,
    pair: Pair,
    timestamp: u64,
    rate: u64,
) -> Result<(), RateError> {
    let insert = format!(
        "INSERT INTO {key}_rate (timestamp, {key}) VALUES ($1, $2)
         ON CONFLICT (timestamp) DO UPDATE SET {key} = EXCLUDED.{key}",
        key = pair.key
    );
    sqlx::query(&insert)
        .bind(timestamp as i64)
        .bind(rate as i64)
        .execute(pool)
        .await
        .map_err(|err| {
            error!(error = %err, timestamp, pair = pair.key, "failed to persist rate");
            RateError::StorageUnavailable
        })?;
    Ok(())
}

pub fn usd_price_to_btc_usdt(usd_price: &str) -> Result<u64, &'static str> {
    usd_price_to_rate(usd_price, BTC_USDT.units_per_coin)
}

pub fn usd_price_to_eth_usdt(usd_price: &str) -> Result<u64, &'static str> {
    usd_price_to_rate(usd_price, ETH_USDT.units_per_coin)
}

fn usd_price_to_rate(usd_price: &str, units_per_coin: f64) -> Result<u64, &'static str> {
    let price: f64 = usd_price.parse().map_err(|_| "invalid price")?;
    if !price.is_finite() || price <= 0.0 {
        return Err("invalid price");
    }
    let rate = (units_per_coin / price).round();
    if rate <= 0.0 || rate > u64::MAX as f64 {
        return Err("invalid price");
    }
    Ok(rate as u64)
}

#[derive(Debug, PartialEq, Eq)]
pub enum RateError {
    InvalidTimestamp,
    InvalidRate(&'static str),
    StorageUnavailable,
    UpstreamUnavailable,
}

fn validate_timestamp(timestamp: u64) -> Result<(), &'static str> {
    if timestamp < crate::TIMESTAMP_MIN || timestamp > crate::TIMESTAMP_MAX {
        return Err("timestamp out of allowed range");
    }
    Ok(())
}

impl RateError {
    fn body(&self) -> ErrorBody {
        ErrorBody {
            error: match self {
                RateError::InvalidTimestamp => "invalid timestamp",
                RateError::InvalidRate(message) => message,
                RateError::StorageUnavailable => "storage unavailable",
                RateError::UpstreamUnavailable => "rate upstream unavailable",
            }
            .into(),
        }
    }
}

impl IntoResponse for RateError {
    fn into_response(self) -> Response {
        let body = self.body();
        let status = match self {
            RateError::InvalidTimestamp => StatusCode::BAD_REQUEST,
            RateError::InvalidRate(_) => StatusCode::INTERNAL_SERVER_ERROR,
            RateError::StorageUnavailable => StatusCode::SERVICE_UNAVAILABLE,
            RateError::UpstreamUnavailable => StatusCode::BAD_GATEWAY,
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
        assert!(doc.paths.paths.contains_key("/eth/usdt"));
    }
}
