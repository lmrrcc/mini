pub mod api;
pub mod auth;
pub mod config;
pub mod error;
pub mod security;

#[derive(Debug, PartialEq, Eq, thiserror::Error)]
pub enum AddressValidationError {
    #[error("bitcoin address must not be empty")]
    Empty,
    #[error("bitcoin address length must be between 14 and 90 characters")]
    InvalidLength,
    #[error("bitcoin address must start with bc1 or tb1")]
    UnsupportedPrefix,
    #[error("bitcoin address must contain only alphanumeric characters")]
    InvalidCharacters,
}

#[derive(Debug, PartialEq, Eq, thiserror::Error)]
pub enum TimestampValidationError {
    #[error("timestamp must be between {TIMESTAMP_MIN_SECONDS} and {TIMESTAMP_MAX_SECONDS} unix seconds")]
    OutOfRange,
}

#[derive(Debug, PartialEq, Eq, thiserror::Error)]
pub enum RateConversionError {
    #[error("btc usdt rate must be greater than zero")]
    ZeroRate,
}

pub fn owner_log_id(email: &str) -> String {
    use std::hash::{Hash, Hasher};
    let mut hasher = std::collections::hash_map::DefaultHasher::new();
    email.hash(&mut hasher);
    format!("owner:{:016x}", hasher.finish())
}

pub fn greet(name: &str) -> String {
    format!("hello, {name}")
}

pub const TIMESTAMP_MIN_SECONDS: u64 = 1_577_836_800;
pub const TIMESTAMP_MAX_SECONDS: u64 = 2_000_000_000;
pub const ADDRESS_MIN_LENGTH: usize = 14;
pub const ADDRESS_MAX_LENGTH: usize = 90;

pub fn validate_bitcoin_address(address: &str) -> Result<(), AddressValidationError> {
    let trimmed = address.trim();
    if trimmed.is_empty() {
        return Err(AddressValidationError::Empty);
    }
    if trimmed.len() < ADDRESS_MIN_LENGTH || trimmed.len() > ADDRESS_MAX_LENGTH {
        return Err(AddressValidationError::InvalidLength);
    }
    let lower = trimmed.to_ascii_lowercase();
    if !lower.starts_with("bc1") && !lower.starts_with("tb1") {
        return Err(AddressValidationError::UnsupportedPrefix);
    }
    if !trimmed.chars().all(|ch| ch.is_ascii_alphanumeric()) {
        return Err(AddressValidationError::InvalidCharacters);
    }
    Ok(())
}

pub fn validate_timestamp(timestamp: u64) -> Result<(), TimestampValidationError> {
    if !(TIMESTAMP_MIN_SECONDS..=TIMESTAMP_MAX_SECONDS).contains(&timestamp) {
        return Err(TimestampValidationError::OutOfRange);
    }
    Ok(())
}

pub fn compute_usdt_from_sats(
    address_amount_sats: u64,
    btc_usdt_sat_per_usdt: u64,
) -> Result<f64, RateConversionError> {
    if btc_usdt_sat_per_usdt == 0 {
        return Err(RateConversionError::ZeroRate);
    }
    Ok(address_amount_sats as f64 / btc_usdt_sat_per_usdt as f64)
}

#[cfg(test)]
mod unit_tests {
    use super::{compute_usdt_from_sats, greet, validate_bitcoin_address, validate_timestamp};
    use test_it_core::assert_greeting;

    #[test]
    fn greet_formats_message() {
        assert_eq!(greet("world"), "hello, world");
    }

    #[test]
    fn greet_via_test_it_helper() {
        assert_greeting("integration", greet);
    }

    #[test]
    fn compute_usdt_from_sats_uses_mcap_rate() {
        let usdt = compute_usdt_from_sats(150_000, 6_500_000).expect("rate");
        assert!((usdt - 150_000.0 / 6_500_000.0).abs() < f64::EPSILON);
    }

    #[test]
    fn compute_usdt_from_sats_rejects_zero_rate() {
        assert!(compute_usdt_from_sats(150_000, 0).is_err());
    }

    #[test]
    fn validate_bitcoin_address_accepts_segwit() {
        assert!(validate_bitcoin_address("bc1qxy2kgdygjrsqtzq2n0yrf2493p83kkfjhx0wlh").is_ok());
    }

    #[test]
    fn validate_bitcoin_address_rejects_empty() {
        assert!(validate_bitcoin_address("  ").is_err());
    }

    #[test]
    fn validate_timestamp_accepts_known_epoch() {
        assert!(validate_timestamp(1_710_000_000).is_ok());
    }

    #[test]
    fn validate_timestamp_rejects_future_epoch() {
        assert!(validate_timestamp(9_999_999_999).is_err());
    }
}
