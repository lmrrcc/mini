use std::sync::Arc;

use axum::{
    extract::{Extension, Path, Query, State},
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

use crate::auth::{load_jwt_settings, require_jwt, AuthUser};
use crate::config::{self, validate_database_url};
use crate::security;
use crate::{
    compute_usdt_from_sats, sum_address_amounts, validate_bitcoin_address, validate_timestamp,
};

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
pub struct HealthResponse {
    pub status: &'static str,
}

#[derive(Deserialize, utoipa::ToSchema)]
pub struct AddressQuery {
    pub timestamp: Option<u64>,
}

#[derive(Deserialize)]
struct McapBtcUsdtResponse {
    btc_usdt: u64,
}

#[derive(Deserialize, utoipa::ToSchema)]
pub struct RegisterAddressRequest {
    pub address: String,
}

#[derive(Serialize, Deserialize, utoipa::ToSchema)]
pub struct RegisterAddressResponse {
    pub address: String,
}

#[derive(Serialize, Deserialize, utoipa::ToSchema)]
pub struct AddressListResponse {
    pub addresses: Vec<String>,
}

#[derive(Serialize, Deserialize, utoipa::ToSchema)]
pub struct PortfolioTotal {
    pub address_count: u64,
    pub address_amount: u64,
    pub usdt: f64,
}

#[derive(Serialize, utoipa::ToSchema)]
pub struct ErrorBody {
    pub error: String,
}

#[derive(OpenApi)]
#[openapi(
    paths(
        health,
        bitcoin_address,
        register_address,
        list_addresses,
        portfolio_total
    ),
    components(schemas(
        HealthResponse,
        AddressValue,
        TokenBalance,
        RegisterAddressRequest,
        RegisterAddressResponse,
        AddressListResponse,
        PortfolioTotal,
        ErrorBody
    )),
    info(title = "mini-rs-api", version = "1.0.0")
)]
struct ApiDoc;

pub async fn router() -> Result<Router, String> {
    let mcap_url = config::required_service_url("MCAP_URL")?;
    let blockchain_api_base = config::blockchain_api_base()?;
    let issuer = config::required_env("OKTA_ISSUER")?;
    let audience = config::required_env("OKTA_AUDIENCE")?;
    let database_url = config::required_env("DATABASE_URL")?;
    validate_database_url(&database_url)?;
    let http = Client::new();
    let jwt = load_jwt_settings(&http, &issuer, audience).await?;
    let db = PgPoolOptions::new()
        .max_connections(5)
        .connect(&database_url)
        .await
        .map_err(|err| {
            error!(error = %err, "database connection failed");
            format!("database connection failed: {err}")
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
    let protected = Router::new()
        .route(
            "/bitcoin/addresses",
            get(list_addresses).post(register_address),
        )
        .route("/bitcoin/addresses/total", get(portfolio_total))
        .route_layer(middleware::from_fn_with_state(shared.clone(), require_jwt))
        .with_state(shared.clone());
    Router::new()
        .route("/health", get(health))
        .route("/bitcoin/address/{address}", get(bitcoin_address))
        .route("/api-docs/openapi.json", get(openapi_spec))
        .merge(protected)
        .layer(middleware::from_fn(security::apply_security_headers))
        .with_state(shared)
}

async fn openapi_spec() -> Json<utoipa::openapi::OpenApi> {
    Json(ApiDoc::openapi())
}

async fn init_schema(pool: &PgPool) -> Result<(), String> {
    sqlx::query(
        "CREATE TABLE IF NOT EXISTS registered_bitcoin_address (
            address TEXT PRIMARY KEY,
            owner_email TEXT NOT NULL
        )",
    )
    .execute(pool)
    .await
    .map_err(|err| {
        error!(error = %err, "failed to create registered_bitcoin_address table");
        format!("failed to create registered_bitcoin_address table: {err}")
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
    .map_err(|err| {
        error!(error = %err, "failed to create token_balance table");
        format!("failed to create token_balance table: {err}")
    })?;
    Ok(())
}

#[utoipa::path(
    get,
    path = "/health",
    responses(
        (status = 200, description = "Service health", body = HealthResponse)
    )
)]
async fn health() -> Json<HealthResponse> {
    Json(HealthResponse { status: "ok" })
}

#[utoipa::path(
    get,
    path = "/bitcoin/address/{address}",
    params(
        ("address" = String, Path, description = "Bitcoin address"),
        ("timestamp" = Option<u64>, Query, description = "Unix timestamp for rate lookup")
    ),
    responses(
        (status = 200, description = "Address value", body = AddressValue),
        (status = 400, description = "Invalid input", body = ErrorBody),
        (status = 404, description = "Address not found", body = ErrorBody),
        (status = 502, description = "Upstream failure", body = ErrorBody)
    )
)]
async fn bitcoin_address(
    State(state): State<Arc<AppState>>,
    Path(address): Path<String>,
    Query(query): Query<AddressQuery>,
) -> Result<Json<AddressValue>, ApiError> {
    validate_bitcoin_address(&address).map_err(|_| ApiError::InvalidAddress)?;
    let timestamp = query.timestamp.unwrap_or(1_710_000_000);
    validate_timestamp(timestamp).map_err(|_| ApiError::InvalidTimestamp)?;
    let btc_usdt = fetch_btc_usdt(&state, timestamp).await?;
    let address_amount = lookup_address_amount_sats(&state, &address).await?;
    let usdt =
        compute_usdt_from_sats(address_amount, btc_usdt).map_err(|_| ApiError::InvalidRate)?;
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
    request_body = RegisterAddressRequest,
    responses(
        (status = 201, description = "Address registered", body = RegisterAddressResponse),
        (status = 400, description = "Invalid input", body = ErrorBody),
        (status = 401, description = "Unauthorized", body = ErrorBody),
        (status = 409, description = "Address conflict", body = ErrorBody),
        (status = 503, description = "Storage unavailable", body = ErrorBody)
    ),
    security(("bearer_auth" = []))
)]
async fn register_address(
    State(state): State<Arc<AppState>>,
    Extension(user): Extension<AuthUser>,
    Json(body): Json<RegisterAddressRequest>,
) -> Result<(StatusCode, Json<RegisterAddressResponse>), ApiError> {
    validate_bitcoin_address(&body.address).map_err(|_| ApiError::InvalidAddress)?;
    let address = body.address.trim().to_string();
    let owner = user.log_id();
    let existing: Option<(String,)> =
        sqlx::query_as("SELECT owner_email FROM registered_bitcoin_address WHERE address = $1")
            .bind(&address)
            .fetch_optional(&state.db)
            .await
            .map_err(|err| {
                error!(error = %err, owner = %owner, "failed to lookup registered address");
                ApiError::StorageUnavailable
            })?;
    if let Some((owner_email,)) = existing {
        if owner_email == user.email {
            return Ok((
                StatusCode::CREATED,
                Json(RegisterAddressResponse { address }),
            ));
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
            ApiError::StorageUnavailable
        })?;
    Ok((
        StatusCode::CREATED,
        Json(RegisterAddressResponse { address }),
    ))
}

#[utoipa::path(
    get,
    path = "/bitcoin/addresses",
    responses(
        (status = 200, description = "Registered addresses", body = AddressListResponse),
        (status = 401, description = "Unauthorized", body = ErrorBody),
        (status = 503, description = "Storage unavailable", body = ErrorBody)
    ),
    security(("bearer_auth" = []))
)]
async fn list_addresses(
    State(state): State<Arc<AppState>>,
    Extension(user): Extension<AuthUser>,
) -> Result<Json<AddressListResponse>, ApiError> {
    Ok(Json(AddressListResponse {
        addresses: registered_addresses(&state.db, &user).await?,
    }))
}

async fn registered_addresses(pool: &PgPool, user: &AuthUser) -> Result<Vec<String>, ApiError> {
    let owner = user.log_id();
    let rows: Vec<(String,)> = sqlx::query_as(
        "SELECT address FROM registered_bitcoin_address WHERE owner_email = $1 ORDER BY address",
    )
    .bind(&user.email)
    .fetch_all(pool)
    .await
    .map_err(|err| {
        error!(error = %err, owner = %owner, "failed to list registered addresses");
        ApiError::StorageUnavailable
    })?;
    Ok(rows.into_iter().map(|row| row.0).collect())
}

#[utoipa::path(
    get,
    path = "/bitcoin/addresses/total",
    params(
        ("timestamp" = Option<u64>, Query, description = "Unix timestamp for rate lookup")
    ),
    responses(
        (status = 200, description = "Value of the registered addresses", body = PortfolioTotal),
        (status = 400, description = "Invalid input", body = ErrorBody),
        (status = 401, description = "Unauthorized", body = ErrorBody),
        (status = 502, description = "Upstream failure", body = ErrorBody),
        (status = 503, description = "Storage unavailable", body = ErrorBody)
    ),
    security(("bearer_auth" = []))
)]
async fn portfolio_total(
    State(state): State<Arc<AppState>>,
    Extension(user): Extension<AuthUser>,
    Query(query): Query<AddressQuery>,
) -> Result<Json<PortfolioTotal>, ApiError> {
    let timestamp = query.timestamp.unwrap_or(1_710_000_000);
    validate_timestamp(timestamp).map_err(|_| ApiError::InvalidTimestamp)?;
    let addresses = registered_addresses(&state.db, &user).await?;
    let btc_usdt = fetch_btc_usdt(&state, timestamp).await?;
    let mut amounts = Vec::with_capacity(addresses.len());
    for address in &addresses {
        amounts.push(match lookup_address_amount_sats(&state, address).await {
            Err(ApiError::AddressNotFound) => 0,
            amount => amount?,
        });
    }
    let address_amount = sum_address_amounts(&amounts);
    let usdt =
        compute_usdt_from_sats(address_amount, btc_usdt).map_err(|_| ApiError::InvalidRate)?;
    Ok(Json(PortfolioTotal {
        address_count: addresses.len() as u64,
        address_amount,
        usdt,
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

async fn lookup_address_amount_sats(state: &AppState, address: &str) -> Result<u64, ApiError> {
    let trimmed = address.trim();
    let url = format!(
        "{}/address/{}",
        state.blockchain_api_base.trim_end_matches('/'),
        trimmed
    );
    let response = state.http.get(url).send().await.map_err(|err| {
        error!(error = %err, address = %trimmed, "blockchain balance request failed");
        ApiError::BlockchainUnavailable
    })?;
    if response.status() == StatusCode::NOT_FOUND {
        return Err(ApiError::AddressNotFound);
    }
    if !response.status().is_success() {
        error!(status = %response.status(), address = %trimmed, "blockchain balance request rejected");
        return Err(ApiError::BlockchainUnavailable);
    }
    let body: BlockstreamAddressStats = response.json().await.map_err(|err| {
        error!(error = %err, address = %trimmed, "blockchain balance response parse failed");
        ApiError::BlockchainUnavailable
    })?;
    let balance = body
        .chain_stats
        .funded_txo_sum
        .saturating_sub(body.chain_stats.spent_txo_sum);
    if balance == 0 {
        return Err(ApiError::AddressNotFound);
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
        ApiError::StorageUnavailable
    })?;
    if rows.is_empty() {
        Ok(None)
    } else {
        Ok(Some(
            rows.into_iter()
                .map(|(token_id, token_name, token_amount)| TokenBalance {
                    token_id,
                    token_name,
                    token_amount: token_amount as u64,
                })
                .collect(),
        ))
    }
}

async fn fetch_btc_usdt(state: &AppState, timestamp: u64) -> Result<u64, ApiError> {
    let url = format!(
        "{}/btc/usdt?timestamp={timestamp}",
        state.mcap_url.trim_end_matches('/')
    );
    let response = state.http.get(url).send().await.map_err(|err| {
        error!(error = %err, timestamp, "mcap request failed");
        ApiError::McapUnavailable
    })?;
    if !response.status().is_success() {
        error!(status = %response.status(), timestamp, "mcap request rejected");
        return Err(ApiError::McapUnavailable);
    }
    let body: McapBtcUsdtResponse = response.json().await.map_err(|err| {
        error!(error = %err, timestamp, "mcap response parse failed");
        ApiError::McapUnavailable
    })?;
    if body.btc_usdt == 0 {
        error!(timestamp, "mcap returned zero btc usdt rate");
        return Err(ApiError::InvalidRate);
    }
    Ok(body.btc_usdt)
}

#[derive(Debug)]
enum ApiError {
    McapUnavailable,
    BlockchainUnavailable,
    InvalidAddress,
    InvalidTimestamp,
    InvalidRate,
    AddressNotFound,
    StorageUnavailable,
    Conflict,
}

impl ApiError {
    fn body(&self) -> ErrorBody {
        ErrorBody {
            error: match self {
                ApiError::McapUnavailable => "mcap unavailable",
                ApiError::BlockchainUnavailable => "blockchain unavailable",
                ApiError::InvalidAddress => "invalid address",
                ApiError::InvalidTimestamp => "invalid timestamp",
                ApiError::InvalidRate => "invalid btc usdt rate",
                ApiError::AddressNotFound => "address balance not found",
                ApiError::StorageUnavailable => "storage unavailable",
                ApiError::Conflict => "address already registered",
            }
            .into(),
        }
    }
}

impl IntoResponse for ApiError {
    fn into_response(self) -> Response {
        let body = self.body();
        let status = match self {
            ApiError::McapUnavailable | ApiError::BlockchainUnavailable | ApiError::InvalidRate => {
                StatusCode::BAD_GATEWAY
            }
            ApiError::InvalidAddress | ApiError::InvalidTimestamp => StatusCode::BAD_REQUEST,
            ApiError::AddressNotFound => StatusCode::NOT_FOUND,
            ApiError::StorageUnavailable => StatusCode::SERVICE_UNAVAILABLE,
            ApiError::Conflict => StatusCode::CONFLICT,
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
        assert!(doc.paths.paths.contains_key("/bitcoin/address/{address}"));
    }
}
