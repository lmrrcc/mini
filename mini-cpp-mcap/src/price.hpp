#pragma once
#include <cstdint>
#include <stdexcept>
#include <string>

struct RateFailure : std::runtime_error {
    int status;
    RateFailure(int status, const std::string& message) : std::runtime_error(message), status(status) {}
};
std::uint64_t convert_price(const std::string& price);
std::uint64_t parse_timestamp(const std::string& text);
