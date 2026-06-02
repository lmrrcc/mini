use axum::serve;
use mini_rs_api::api;
use tracing::error;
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

async fn run() -> Result<(), String> {
    let addr = std::env::var("MINI_RUST_ADDR").unwrap_or_else(|_| "0.0.0.0:3000".into());
    let listener = tokio::net::TcpListener::bind(&addr)
        .await
        .map_err(|err| {
            error!(error = %err, %addr, "bind failed");
            format!("bind {addr}: {err}")
        })?;
    let app = api::router().await?;
    serve(listener, app)
        .await
        .map_err(|err| {
            error!(error = %err, "serve failed");
            format!("serve: {err}")
        })
}
