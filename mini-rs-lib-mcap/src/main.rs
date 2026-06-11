use mini_rs_lib_mcap::error::StartupError;
use tracing::{error, info};
use tracing_subscriber::EnvFilter;

#[tokio::main]
async fn main() {
    tracing_subscriber::fmt()
        .with_env_filter(EnvFilter::from_default_env())
        .init();
    if let Err(err) = run().await {
        error!(error = %err, "mini-rs-lib-mcap failed");
        std::process::exit(1);
    }
}

async fn run() -> Result<(), StartupError> {
    let address =
        std::env::var("MINI_RUST_LIB_MCAP_ADDR").unwrap_or_else(|_| "0.0.0.0:3001".into());
    let port = address.split(':').next_back().unwrap();
    let listener = tokio::net::TcpListener::bind(&address)
        .await
        .map_err(|source| StartupError::Bind {
            address: address.clone(),
            source,
        })?;
    info!(%address, %port, "mini-rs-lib-mcap listening");
    let app = mini_rs_lib_mcap::api::router().await?;
    axum::serve(listener, app).await.map_err(StartupError::Serve)
}
