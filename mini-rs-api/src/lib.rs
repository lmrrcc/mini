pub mod api;
pub mod auth;
pub mod config;
pub mod security;

pub fn owner_log_id(email: &str) -> String {
    use std::hash::{Hash, Hasher};
    let mut hasher = std::collections::hash_map::DefaultHasher::new();
    email.hash(&mut hasher);
    format!("owner:{:016x}", hasher.finish())
}

pub fn greet(name: &str) -> String {
    format!("hello, {name}")
}

pub const TIMESTAMP_MIN: u64 = 1_577_836_800;
pub const TIMESTAMP_MAX: u64 = 2_000_000_000;

pub fn validate_bitcoin_address(address: &str) -> Result<(), &'static str> {
    let trimmed = address.trim();
    if trimmed.is_empty() {
        return Err("empty address");
    }
    if trimmed.len() < 14 || trimmed.len() > 90 {
        return Err("invalid address length");
    }
    let lower = trimmed.to_ascii_lowercase();
    if !lower.starts_with("bc1") && !lower.starts_with("tb1") {
        return Err("unsupported address prefix");
    }
    if !trimmed.chars().all(|ch| ch.is_ascii_alphanumeric()) {
        return Err("invalid address characters");
    }
    Ok(())
}

pub fn validate_timestamp(timestamp: u64) -> Result<(), &'static str> {
    if timestamp < TIMESTAMP_MIN || timestamp > TIMESTAMP_MAX {
        return Err("timestamp out of allowed range");
    }
    Ok(())
}

pub fn compute_usdt_from_sats(
    address_amount_sats: u64,
    btc_usdt_sat_per_usdt: u64,
) -> Result<f64, &'static str> {
    if btc_usdt_sat_per_usdt == 0 {
        return Err("invalid btc usdt rate");
    }
    Ok(address_amount_sats as f64 / btc_usdt_sat_per_usdt as f64)
}

pub fn sum_address_amounts(amounts: &[u64]) -> u64 {
    amounts
        .iter()
        .fold(0, |total, amount| total.saturating_add(*amount))
}

#[cfg(test)]
mod unit_tests {
    use super::{
        compute_usdt_from_sats, greet, sum_address_amounts, validate_bitcoin_address,
        validate_timestamp,
    };
    use cherry_test_core::assert_greeting;

    #[test]
    fn greet_formats_message() {
        assert_eq!(greet("world"), "hello, world");
    }

    #[test]
    fn greet_via_cherry_test_helper() {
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
    fn sum_address_amounts_adds_every_address() {
        assert_eq!(sum_address_amounts(&[150_000, 50_000, 1]), 200_001);
    }

    #[test]
    fn sum_address_amounts_of_no_address_is_zero() {
        assert_eq!(sum_address_amounts(&[]), 0);
    }

    #[test]
    fn sum_address_amounts_stops_at_the_largest_amount() {
        assert_eq!(sum_address_amounts(&[u64::MAX, 1]), u64::MAX);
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
// review-it submodule smoke
