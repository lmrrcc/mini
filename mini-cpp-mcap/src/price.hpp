#pragma once
#include <cstdint>
#include <stdexcept>
#include <string>

struct RateFailure : std::runtime_error {
    int status;
    RateFailure(int status, const std::string& message) : std::runtime_error(message), status(status) {}
};
struct Pair {
    const char* path;
    const char* symbol;
    const char* key;
    double units_per_coin;
    const char* unit;
    const char* invalid_rate;
};
inline constexpr Pair BTC_USDT{"/btc/usdt", "BTCUSDT", "btc_usdt", 100000000.0, "sat_usdt", "invalid btc usdt rate"};
inline constexpr Pair ETH_USDT{"/eth/usdt", "ETHUSDT", "eth_usdt", 1000000000.0, "gwei_usdt", "invalid eth usdt rate"};
std::uint64_t convert_price(const Pair& pair, const std::string& price);
std::uint64_t parse_timestamp(const std::string& text);
