use crate::error::ConfigError;

pub fn required_env(name: &str) -> Result<String, ConfigError> {
    std::env::var(name).map_err(|_| ConfigError::MissingEnvironmentVariable { name: name.into() })
}

pub fn env_flag(name: &str) -> bool {
    std::env::var(name)
        .map(|value| value == "1" || value.eq_ignore_ascii_case("true"))
        .unwrap_or(false)
}

pub fn validate_database_url(url: &str) -> Result<(), ConfigError> {
    if env_flag("MINI_REQUIRE_DB_TLS") && !url.contains("sslmode=require") {
        return Err(ConfigError::DatabaseTlsRequired);
    }
    Ok(())
}

pub fn validate_service_url(name: &str, url: &str) -> Result<String, ConfigError> {
    let trimmed = url.trim().trim_end_matches('/');
    if trimmed.is_empty() {
        return Err(ConfigError::EmptyServiceUrl { name: name.into() });
    }
    if env_flag("MINI_REQUIRE_HTTPS_UPSTREAM") && trimmed.starts_with("http://") {
        return Err(ConfigError::InsecureServiceUrl { name: name.into() });
    }
    Ok(trimmed.to_string())
}

pub fn required_service_url(name: &str) -> Result<String, ConfigError> {
    let raw = required_env(name)?;
    validate_service_url(name, &raw)
}

pub fn blockchain_api_base() -> Result<String, ConfigError> {
    match std::env::var("BLOCKCHAIN_API_BASE") {
        Ok(raw) => validate_service_url("BLOCKCHAIN_API_BASE", &raw),
        Err(_) if env_flag("MINI_DEV_DEFAULTS") => Ok("https://blockstream.info/api".to_string()),
        Err(_) => Err(ConfigError::MissingEnvironmentVariable {
            name: "BLOCKCHAIN_API_BASE".into(),
        }),
    }
}
