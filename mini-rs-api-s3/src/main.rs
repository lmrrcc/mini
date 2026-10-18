use mini_rs_api_s3::{Config, Server};
use std::io::Write;
use std::path::PathBuf;

fn main() {
    let mut config = Config {
        addr: std::env::var("MINI_S3_API_ADDR").unwrap_or_else(|_| "127.0.0.1:3200".into()),
        file: match std::env::var("MINI_S3_FILE") {
            Ok(path) if path.is_empty() => None,
            Ok(path) => Some(PathBuf::from(path)),
            Err(_) => Some(PathBuf::from("mini-s3.db")),
        },
        fsync: std::env::var("MINI_S3_FSYNC").is_ok_and(|v| v == "1"),
    };
    let args: Vec<String> = std::env::args().skip(1).collect();
    let mut i = 0;
    while i < args.len() {
        match (args[i].as_str(), args.get(i + 1)) {
            ("--addr", Some(addr)) => {
                config.addr = addr.clone();
                i += 1;
            }
            ("--file", Some(path)) => {
                config.file = Some(PathBuf::from(path));
                i += 1;
            }
            ("--memory", _) => config.file = None,
            ("--fsync", _) => config.fsync = true,
            _ => usage(),
        }
        i += 1;
    }
    let server = Server::bind(&config).unwrap_or_else(|e| {
        eprintln!("mini-rs-api-s3: {e}");
        std::process::exit(1);
    });
    let addr = server.local_addr().map(|a| a.to_string()).unwrap_or(config.addr.clone());
    match &config.file {
        Some(path) => println!("mini-rs-api-s3 listening on http://{addr} file {}", path.display()),
        None => println!("mini-rs-api-s3 listening on http://{addr} in memory"),
    }
    let _ = std::io::stdout().flush();
    server.run();
}

fn usage() -> ! {
    eprintln!("usage: mini-rs-api-s3 [--addr 127.0.0.1:3200] [--file mini-s3.db | --memory] [--fsync]");
    eprintln!("env:   MINI_S3_API_ADDR, MINI_S3_FILE (empty = memory), MINI_S3_FSYNC=1");
    std::process::exit(2)
}
