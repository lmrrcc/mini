#include "price.hpp"
#include <charconv>
#include <cmath>
#include <limits>

std::uint64_t convert_price(const Pair& pair, const std::string& price) {
    double value = 0;
    auto [end, error] = std::from_chars(price.data(), price.data() + price.size(), value);
    double rounded = std::round(pair.units_per_coin / value);
    if (error != std::errc() || end != price.data() + price.size() || !std::isfinite(value) || value <= 0 || !std::isfinite(rounded) || rounded < 1 || rounded >= static_cast<double>(std::numeric_limits<std::int64_t>::max()))
        throw RateFailure(500, pair.invalid_rate);
    return static_cast<std::uint64_t>(rounded);
}

std::uint64_t parse_timestamp(const std::string& text) {
    auto begin = text.data();
    auto end = begin + text.size();
    if (begin == end) throw std::invalid_argument("timestamp: cannot parse integer from empty string");
    if (begin != end && *begin == '+') ++begin;
    if (begin == end) throw std::invalid_argument("timestamp: invalid digit found in string");
    std::uint64_t value = 0;
    auto [last, error] = std::from_chars(begin, end, value);
    if (error == std::errc::result_out_of_range) throw std::invalid_argument("timestamp: number too large to fit in target type");
    if (error != std::errc() || last != end) throw std::invalid_argument("timestamp: invalid digit found in string");
    if (value < 1577836800 || value > 2000000000) throw RateFailure(400, "invalid timestamp");
    return value;
}
