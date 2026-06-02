use mini_rs_api_okta::router;
use tracing::error;
use tracing_subscriber::EnvFilter;

#[tokio::main]
async fn main() {
    tracing_subscriber::fmt()
        .with_env_filter(EnvFilter::from_default_env())
        .init();
    if let Err(err) = run().await {
        error!(error = %err, "mini-rs-api-okta failed");
        std::process::exit(1);
    }
}

async fn run() -> Result<(), String> {
    let addr = std::env::var("MINI_OKTA_API_ADDR").unwrap_or_else(|_| "0.0.0.0:3100".into());
    let listener = tokio::net::TcpListener::bind(&addr)
        .await
        .map_err(|err| format!("bind {addr}: {err}"))?;
    tracing::info!(%addr, "mock okta api listening");
    let app = router()?;
    axum::serve(listener, app)
        .await
        .map_err(|err| format!("serve: {err}"))
}
