use axum::serve;
use mini_rs_api::{api, error::StartupError};
use tracing::{error, info};
use tracing_subscriber::EnvFilter;

#[tokio::main]
async fn main() {
    tracing_subscriber::fmt()
        .with_env_filter(EnvFilter::from_default_env())
        .init();
    if let Err(err) = run().await {
        error!(error = %err, "mini-rs-api failed");
        std::process::exit(1);
    }
}

async fn run() -> Result<(), StartupError> {
    let address = std::env::var("MINI_RUST_ADDR").unwrap_or_else(|_| "0.0.0.0:3000".into());
    let listener = tokio::net::TcpListener::bind(&address)
        .await
        .map_err(|source| StartupError::Bind {
            address: address.clone(),
            source,
        })?;
    info!(%address, "mini-rs-api listening");
    let app = api::router().await?;
    serve(listener, app).await.map_err(StartupError::Serve)
}
