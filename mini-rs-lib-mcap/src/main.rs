use tracing::error;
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

async fn run() -> Result<(), String> {
    let addr = std::env::var("MINI_RUST_LIB_MCAP_ADDR").unwrap_or_else(|_| "0.0.0.0:3001".into());
    let listener = tokio::net::TcpListener::bind(&addr)
        .await
        .map_err(|err| {
            error!(error = %err, %addr, "bind failed");
            format!("bind {addr}: {err}")
        })?;
    let app = mini_rs_lib_mcap::api::router().await?;
    axum::serve(listener, app)
        .with_graceful_shutdown(shutdown())
        .await
        .map_err(|err| {
            error!(error = %err, "serve failed");
            format!("serve: {err}")
        })
}

async fn shutdown() {
    #[cfg(unix)]
    {
        match tokio::signal::unix::signal(tokio::signal::unix::SignalKind::terminate()) {
            Ok(mut terminate) => {
                tokio::select! {
                    result = tokio::signal::ctrl_c() => {
                        if let Err(error) = result { tracing::error!(%error, "interrupt handler failed"); }
                    }
                    _ = terminate.recv() => {}
                }
            }
            Err(error) => { tracing::error!(%error, "termination handler failed"); }
        }
    }
    #[cfg(not(unix))]
    if let Err(error) = tokio::signal::ctrl_c().await { tracing::error!(%error, "interrupt handler failed"); }
}
