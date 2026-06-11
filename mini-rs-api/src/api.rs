use std::sync::Arc;

use axum::{
    extract::{Extension, Path, Query, State},
    http::StatusCode,
    middleware,
    routing::get,
    Json, Router,
};
use reqwest::Client;
use serde::{Deserialize, Serialize};
use sqlx::postgres::PgPoolOptions;
use sqlx::PgPool;
use tracing::error;
use utoipa::OpenApi;

use crate::auth::{load_jwt_settings, require_jwt, AuthUser};
use crate::config::{self, validate_database_url};
use crate::error::{ApiError, ErrorBody, StartupError};
use crate::security::{self, SecurityHeadersConfig};
use crate::{compute_usdt_from_sats, validate_bitcoin_address, validate_timestamp};
use crate::{TIMESTAMP_MAX_SECONDS, TIMESTAMP_MIN_SECONDS};

const DATABASE_MAX_CONNECTIONS: u32 = 5;
const ADDRESS_LIST_LIMIT: i64 = 100;

#[derive(Clone)]
pub struct AppState {
    pub mcap_url: String,
    pub blockchain_api_base: String,
    pub http: Client,
    pub jwt: crate::auth::JwtSettings,
    pub db: PgPool,
}

#[derive(Serialize, utoipa::ToSchema)]
pub struct AddressValue {
    pub address: String,
    pub address_amount: u64,
    pub usdt: f64,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub token: Option<Vec<TokenBalance>>,
}

#[derive(Serialize, utoipa::ToSchema)]
pub struct TokenBalance {
    pub token_id: String,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub token_name: Option<String>,
    pub token_amount: u64,
}

#[derive(Serialize, utoipa::ToSchema)]
pub struct HealthStatus {
    pub status: &'static str,
}

#[derive(Debug, Deserialize, utoipa::ToSchema)]
pub struct AddressValueQuery {
    pub timestamp: Option<u64>,
}

#[derive(Deserialize)]
struct MarketCapRate {
    btc_usdt: u64,
}

#[derive(Debug, Deserialize, utoipa::ToSchema)]
pub struct RegisterAddress {
    pub address: String,
}

#[derive(Serialize, Deserialize, utoipa::ToSchema)]
pub struct RegisteredAddress {
    pub address: String,
}

#[derive(Serialize, Deserialize, utoipa::ToSchema)]
pub struct RegisteredAddressList {
    pub addresses: Vec<String>,
}

#[derive(OpenApi)]
#[openapi(
    paths(health, bitcoin_address, register_address, list_addresses),
    components(schemas(
        HealthStatus,
        AddressValue,
        TokenBalance,
        RegisterAddress,
        RegisteredAddress,
        RegisteredAddressList,
        ErrorBody
    )),
    info(title = "mini-rs-api", version = "1.0.0")
)]
struct MiniApiDocumentation;

pub async fn router() -> Result<Router, StartupError> {
    let mcap_url = config::required_service_url("MCAP_URL")?;
    let blockchain_api_base = config::blockchain_api_base()?;
    let issuer = config::required_env("OKTA_ISSUER")?;
    let audience = config::required_env("OKTA_AUDIENCE")?;
    let database_url = config::required_env("DATABASE_URL")?;
    validate_database_url(&database_url)?;
    let http = Client::new();
    let jwt = load_jwt_settings(&http, &issuer, audience).await?;
    let db = PgPoolOptions::new()
        .max_connections(DATABASE_MAX_CONNECTIONS)
        .connect(&database_url)
        .await
        .map_err(|source| {
            error!(error = %source, "database connection failed");
            StartupError::DatabaseConnect(source)
        })?;
    init_schema(&db).await?;
    let state = AppState {
        mcap_url,
        blockchain_api_base,
        http,
        jwt,
        db,
    };
    Ok(router_with_state(state))
}

pub fn router_with_state(state: AppState) -> Router {
    let shared = Arc::new(state);
    let security_config = SecurityHeadersConfig::from_env();
    let protected = Router::new()
        .route(
            "/bitcoin/addresses",
            get(list_addresses).post(register_address),
        )
        .route_layer(middleware::from_fn_with_state(shared.clone(), require_jwt))
        .with_state(shared.clone());
    Router::new()
        .route("/health", get(health))
        .route("/bitcoin/address/{address}", get(bitcoin_address))
        .route("/api-docs/openapi.json", get(openapi_specification))
        .merge(protected)
        .layer(Extension(security_config))
        .layer(middleware::from_fn(security::apply_security_headers))
        .with_state(shared)
}

async fn openapi_specification() -> Json<utoipa::openapi::OpenApi> {
    Json(MiniApiDocumentation::openapi())
}

async fn init_schema(pool: &PgPool) -> Result<(), StartupError> {
    sqlx::query(
        "CREATE TABLE IF NOT EXISTS registered_bitcoin_address (
            address TEXT PRIMARY KEY,
            owner_email TEXT NOT NULL
        )",
    )
    .execute(pool)
    .await
    .map_err(|source| {
        error!(error = %source, "failed to create registered_bitcoin_address table");
        StartupError::DatabaseConnect(source)
    })?;
    sqlx::query(
        "CREATE TABLE IF NOT EXISTS token_balance (
            address TEXT NOT NULL,
            token_id TEXT NOT NULL,
            token_name TEXT,
            token_amount BIGINT NOT NULL,
            PRIMARY KEY (address, token_id)
        )",
    )
    .execute(pool)
    .await
    .map_err(|source| {
        error!(error = %source, "failed to create token_balance table");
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

fn default_rate_timestamp() -> u64 {
    let now = std::time::SystemTime::now()
        .duration_since(std::time::UNIX_EPOCH)
        .map(|elapsed| elapsed.as_secs())
        .unwrap_or(TIMESTAMP_MIN_SECONDS);
    now.clamp(TIMESTAMP_MIN_SECONDS, TIMESTAMP_MAX_SECONDS)
}

#[utoipa::path(
    get,
    path = "/bitcoin/address/{address}",
    params(
        ("address" = String, Path, description = "Bitcoin address in bech32 format, e.g. bc1qxy2kgdygjrsqtzq2n0yrf2493p83kkfjhx0wlh"),
        ("timestamp" = Option<u64>, Query, description = "Unix timestamp in seconds for the rate lookup; defaults to the current time")
    ),
    responses(
        (status = 200, description = "Address value", body = AddressValue),
        (status = 404, description = "Address not found", body = ErrorBody),
        (status = 422, description = "Invalid input", body = ErrorBody),
        (status = 503, description = "Upstream failure", body = ErrorBody)
    )
)]
#[tracing::instrument(skip(state))]
async fn bitcoin_address(
    State(state): State<Arc<AppState>>,
    Path(address): Path<String>,
    Query(query): Query<AddressValueQuery>,
) -> Result<Json<AddressValue>, ApiError> {
    validate_bitcoin_address(&address)
        .map_err(|err| ApiError::validation("invalid_address", err.to_string()))?;
    let timestamp = query.timestamp.unwrap_or_else(default_rate_timestamp);
    validate_timestamp(timestamp)
        .map_err(|err| ApiError::validation("invalid_timestamp", err.to_string()))?;
    let btc_usdt = fetch_btc_usdt(&state, timestamp).await?;
    let address_amount = lookup_address_amount_sats(&state, &address).await?;
    let usdt = compute_usdt_from_sats(address_amount, btc_usdt)
        .map_err(|err| ApiError::validation("invalid_rate", err.to_string()))?;
    let token = lookup_token_balances(&state.db, &address).await?;
    Ok(Json(AddressValue {
        address,
        address_amount,
        usdt,
        token,
    }))
}

#[utoipa::path(
    post,
    path = "/bitcoin/addresses",
    request_body = RegisterAddress,
    responses(
        (status = 201, description = "Address registered", body = RegisteredAddress),
        (status = 401, description = "Unauthorized", body = ErrorBody),
        (status = 409, description = "Address conflict", body = ErrorBody),
        (status = 422, description = "Invalid input", body = ErrorBody),
        (status = 503, description = "Storage unavailable", body = ErrorBody)
    ),
    security(("bearer_auth" = []))
)]
#[tracing::instrument(skip(state, user, body))]
async fn register_address(
    State(state): State<Arc<AppState>>,
    Extension(user): Extension<AuthUser>,
    Json(body): Json<RegisterAddress>,
) -> Result<(StatusCode, Json<RegisteredAddress>), ApiError> {
    validate_bitcoin_address(&body.address)
        .map_err(|err| ApiError::validation("invalid_address", err.to_string()))?;
    let address = body.address.trim().to_string();
    let owner = user.log_id();
    let existing: Option<(String,)> =
        sqlx::query_as("SELECT owner_email FROM registered_bitcoin_address WHERE address = $1")
            .bind(&address)
            .fetch_optional(&state.db)
            .await
            .map_err(|err| {
                error!(error = %err, owner = %owner, "failed to lookup registered address");
                ApiError::Internal
            })?;
    if let Some((owner_email,)) = existing {
        if owner_email == user.email {
            return Ok((StatusCode::CREATED, Json(RegisteredAddress { address })));
        }
        return Err(ApiError::Conflict);
    }
    sqlx::query("INSERT INTO registered_bitcoin_address (address, owner_email) VALUES ($1, $2)")
        .bind(&address)
        .bind(&user.email)
        .execute(&state.db)
        .await
        .map_err(|err| {
            error!(error = %err, owner = %owner, "failed to register bitcoin address");
            ApiError::Internal
        })?;
    Ok((StatusCode::CREATED, Json(RegisteredAddress { address })))
}

#[utoipa::path(
    get,
    path = "/bitcoin/addresses",
    responses(
        (status = 200, description = "Registered addresses for the caller, ordered by address, capped at 100", body = RegisteredAddressList),
        (status = 401, description = "Unauthorized", body = ErrorBody),
        (status = 503, description = "Storage unavailable", body = ErrorBody)
    ),
    security(("bearer_auth" = []))
)]
#[tracing::instrument(skip(state, user))]
async fn list_addresses(
    State(state): State<Arc<AppState>>,
    Extension(user): Extension<AuthUser>,
) -> Result<Json<RegisteredAddressList>, ApiError> {
    let owner = user.log_id();
    let rows: Vec<(String,)> = sqlx::query_as(
        "SELECT address FROM registered_bitcoin_address WHERE owner_email = $1 ORDER BY address LIMIT $2",
    )
    .bind(&user.email)
    .bind(ADDRESS_LIST_LIMIT)
    .fetch_all(&state.db)
    .await
    .map_err(|err| {
        error!(error = %err, owner = %owner, "failed to list registered addresses");
        ApiError::Internal
    })?;
    Ok(Json(RegisteredAddressList {
        addresses: rows.into_iter().map(|row| row.0).collect(),
    }))
}

#[derive(Deserialize)]
struct BlockstreamAddressStats {
    chain_stats: BlockstreamChainStats,
}

#[derive(Deserialize)]
struct BlockstreamChainStats {
    funded_txo_sum: u64,
    spent_txo_sum: u64,
}

#[tracing::instrument(skip(state))]
async fn lookup_address_amount_sats(state: &AppState, address: &str) -> Result<u64, ApiError> {
    let trimmed = address.trim();
    let url = format!(
        "{}/address/{}",
        state.blockchain_api_base.trim_end_matches('/'),
        trimmed
    );
    let response = state.http.get(url).send().await.map_err(|err| {
        error!(error = %err, address = %trimmed, upstream = "blockchain_api", "balance request failed");
        ApiError::UpstreamUnavailable {
            upstream: "blockchain_api",
        }
    })?;
    if response.status() == StatusCode::NOT_FOUND {
        return Err(ApiError::NotFound);
    }
    if !response.status().is_success() {
        error!(status = %response.status(), address = %trimmed, upstream = "blockchain_api", "balance request rejected");
        return Err(ApiError::UpstreamUnavailable {
            upstream: "blockchain_api",
        });
    }
    let body: BlockstreamAddressStats = response.json().await.map_err(|err| {
        error!(error = %err, address = %trimmed, upstream = "blockchain_api", "balance response parse failed");
        ApiError::UpstreamUnavailable {
            upstream: "blockchain_api",
        }
    })?;
    let balance = body
        .chain_stats
        .funded_txo_sum
        .saturating_sub(body.chain_stats.spent_txo_sum);
    if balance == 0 {
        return Err(ApiError::NotFound);
    }
    Ok(balance)
}

async fn lookup_token_balances(
    pool: &PgPool,
    address: &str,
) -> Result<Option<Vec<TokenBalance>>, ApiError> {
    let rows: Vec<(String, Option<String>, i64)> = sqlx::query_as(
        "SELECT token_id, token_name, token_amount FROM token_balance WHERE address = $1 ORDER BY token_id",
    )
    .bind(address.trim())
    .fetch_all(pool)
    .await
    .map_err(|err| {
        error!(error = %err, address = %address, "failed to load token balances");
        ApiError::Internal
    })?;
    if rows.is_empty() {
        return Ok(None);
    }
    let balances = rows
        .into_iter()
        .map(|(token_id, token_name, token_amount)| {
            let token_amount = u64::try_from(token_amount).map_err(|_| {
                error!(%token_id, token_amount, "token amount out of range");
                ApiError::Internal
            })?;
            Ok(TokenBalance {
                token_id,
                token_name,
                token_amount,
            })
        })
        .collect::<Result<Vec<_>, ApiError>>()?;
    Ok(Some(balances))
}

#[tracing::instrument(skip(state))]
async fn fetch_btc_usdt(state: &AppState, timestamp: u64) -> Result<u64, ApiError> {
    let url = format!(
        "{}/btc/usdt?timestamp={timestamp}",
        state.mcap_url.trim_end_matches('/')
    );
    let response = state.http.get(url).send().await.map_err(|err| {
        error!(error = %err, timestamp, upstream = "mcap", "rate request failed");
        ApiError::UpstreamUnavailable { upstream: "mcap" }
    })?;
    if !response.status().is_success() {
        error!(status = %response.status(), timestamp, upstream = "mcap", "rate request rejected");
        return Err(ApiError::UpstreamUnavailable { upstream: "mcap" });
    }
    let body: MarketCapRate = response.json().await.map_err(|err| {
        error!(error = %err, timestamp, upstream = "mcap", "rate response parse failed");
        ApiError::UpstreamUnavailable { upstream: "mcap" }
    })?;
    if body.btc_usdt == 0 {
        error!(timestamp, upstream = "mcap", "received zero btc usdt rate");
        return Err(ApiError::UpstreamUnavailable { upstream: "mcap" });
    }
    Ok(body.btc_usdt)
}

#[cfg(test)]
mod openapi_tests {
    use super::MiniApiDocumentation;
    use utoipa::OpenApi;

    #[test]
    fn openapi_lists_public_paths() {
        let doc = MiniApiDocumentation::openapi();
        assert!(doc.paths.paths.contains_key("/health"));
        assert!(doc.paths.paths.contains_key("/bitcoin/address/{address}"));
    }
}
