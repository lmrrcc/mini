#[derive(Debug, thiserror::Error)]
pub enum ConfigError {
    #[error("missing required environment variable {name}")]
    MissingEnvironmentVariable { name: String },
    #[error("{name} must not be empty")]
    EmptyServiceUrl { name: String },
    #[error("{name} must use https when MINI_REQUIRE_HTTPS_UPSTREAM=1")]
    InsecureServiceUrl { name: String },
    #[error("DATABASE_URL must include sslmode=require when MINI_REQUIRE_DB_TLS=1")]
    DatabaseTlsRequired,
}

pub fn required_env(name: &str) -> Result<String, ConfigError> {
    std::env::var(name).map_err(|_| ConfigError::MissingEnvironmentVariable { name: name.into() })
}

pub fn env_flag(name: &str) -> bool {
    std::env::var(name)
        .map(|value| value == "1" || value.eq_ignore_ascii_case("true"))
        .unwrap_or(false)
}

pub fn database_url() -> Result<String, ConfigError> {
    match std::env::var("DATABASE_URL") {
        Ok(raw) => {
            validate_database_url(&raw)?;
            Ok(raw)
        }
        Err(_) if env_flag("MINI_DEV_DEFAULTS") => {
            Ok("postgres://mini@db:5432/mini?password=mini-dev".to_string())
        }
        Err(_) => Err(ConfigError::MissingEnvironmentVariable {
            name: "DATABASE_URL".into(),
        }),
    }
}

pub fn validate_database_url(url: &str) -> Result<(), ConfigError> {
    if env_flag("MINI_REQUIRE_DB_TLS") && !url.contains("sslmode=require") {
        return Err(ConfigError::DatabaseTlsRequired);
    }
    Ok(())
}

pub fn binance_api_base() -> Result<String, ConfigError> {
    match std::env::var("BINANCE_API_BASE") {
        Ok(raw) => validate_service_url("BINANCE_API_BASE", &raw),
        Err(_) if env_flag("MINI_DEV_DEFAULTS") => Ok("https://api.binance.com".to_string()),
        Err(_) => Err(ConfigError::MissingEnvironmentVariable {
            name: "BINANCE_API_BASE".into(),
        }),
    }
}

fn validate_service_url(name: &str, url: &str) -> Result<String, ConfigError> {
    let trimmed = url.trim().trim_end_matches('/');
    if trimmed.is_empty() {
        return Err(ConfigError::EmptyServiceUrl { name: name.into() });
    }
    if env_flag("MINI_REQUIRE_HTTPS_UPSTREAM") && trimmed.starts_with("http://") {
        return Err(ConfigError::InsecureServiceUrl { name: name.into() });
    }
    Ok(trimmed.to_string())
}
