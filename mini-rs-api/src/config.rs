pub fn required_env(name: &str) -> Result<String, String> {
    std::env::var(name).map_err(|_| format!("missing required environment variable {name}"))
}

pub fn env_flag(name: &str) -> bool {
    std::env::var(name)
        .ok()
        .map(|value| value == "1" || value.eq_ignore_ascii_case("true"))
        .unwrap_or(false)
}

pub fn validate_database_url(url: &str) -> Result<(), String> {
    if env_flag("MINI_REQUIRE_DB_TLS") && !url.contains("sslmode=require") {
        return Err(
            "DATABASE_URL must include sslmode=require when MINI_REQUIRE_DB_TLS=1".into(),
        );
    }
    Ok(())
}

pub fn validate_service_url(name: &str, url: &str) -> Result<String, String> {
    let trimmed = url.trim().trim_end_matches('/');
    if trimmed.is_empty() {
        return Err(format!("{name} must not be empty"));
    }
    if env_flag("MINI_REQUIRE_HTTPS_UPSTREAM") && trimmed.starts_with("http://") {
        return Err(format!(
            "{name} must use https when MINI_REQUIRE_HTTPS_UPSTREAM=1"
        ));
    }
    Ok(trimmed.to_string())
}

pub fn required_service_url(name: &str) -> Result<String, String> {
    let raw = required_env(name)?;
    validate_service_url(name, &raw)
}

pub fn blockchain_api_base() -> Result<String, String> {
    match std::env::var("BLOCKCHAIN_API_BASE") {
        Ok(raw) => validate_service_url("BLOCKCHAIN_API_BASE", &raw),
        Err(_) if env_flag("MINI_DEV_DEFAULTS") => Ok("https://blockstream.info/api".to_string()),
        Err(_) => Err("missing required environment variable BLOCKCHAIN_API_BASE".into()),
    }
}
