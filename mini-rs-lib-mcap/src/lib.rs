pub mod api;
pub mod config;
pub mod security;

pub const TIMESTAMP_MIN: u64 = 1_577_836_800;
pub const TIMESTAMP_MAX: u64 = 2_000_000_000;

#[cfg(test)]
mod unit_tests {
    use crate::api::{usd_price_to_btc_usdt, usd_price_to_eth_usdt, RateError};

    #[test]
    fn timestamp_bounds_match_api_epoch() {
        assert!(1_710_000_000 >= crate::TIMESTAMP_MIN);
        assert!(1_710_000_000 <= crate::TIMESTAMP_MAX);
    }

    #[test]
    fn rate_error_variants_are_distinct() {
        assert_ne!(
            RateError::InvalidTimestamp,
            RateError::InvalidRate("invalid btc usdt rate")
        );
        assert_ne!(
            RateError::InvalidRate("invalid btc usdt rate"),
            RateError::InvalidRate("invalid eth usdt rate")
        );
        assert_ne!(RateError::UpstreamUnavailable, RateError::StorageUnavailable);
    }

    #[test]
    fn usd_price_to_btc_usdt_converts_binance_close() {
        let rate = usd_price_to_btc_usdt("68124.19").expect("rate");
        assert!(rate > 1400 && rate < 1600);
    }

    #[test]
    fn usd_price_to_eth_usdt_converts_binance_close_to_gwei() {
        assert_eq!(usd_price_to_eth_usdt("3406.21"), Ok(293_581));
        assert_eq!(usd_price_to_eth_usdt("400000000"), Ok(3));
        assert!(usd_price_to_eth_usdt("0").is_err());
    }
}
