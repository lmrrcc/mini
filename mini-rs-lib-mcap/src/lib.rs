pub mod api;
pub mod config;
pub mod error;
pub mod security;

pub const TIMESTAMP_MIN_SECONDS: u64 = 1_577_836_800;
pub const TIMESTAMP_MAX_SECONDS: u64 = 2_000_000_000;

#[cfg(test)]
mod unit_tests {
    use crate::api::{usd_price_to_btc_usdt, BtcUsdtError};

    #[test]
    fn timestamp_bounds_match_api_epoch() {
        assert!(1_710_000_000 >= crate::TIMESTAMP_MIN_SECONDS);
        assert!(1_710_000_000 <= crate::TIMESTAMP_MAX_SECONDS);
    }

    #[test]
    fn btc_usdt_error_variants_are_distinct() {
        assert_ne!(BtcUsdtError::InvalidTimestamp, BtcUsdtError::InvalidRate());
        assert_ne!(
            BtcUsdtError::UpstreamUnavailable,
            BtcUsdtError::StorageUnavailable
        );
    }

    #[test]
    fn usd_price_to_btc_usdt_converts_binance_close() {
        let rate = usd_price_to_btc_usdt("68124.19").expect("rate");
        assert!(rate > 1400 && rate < 1600);
    }
}
