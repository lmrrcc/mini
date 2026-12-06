#include "price.hpp"
#include <gtest/gtest.h>

TEST(Price, ConversionAndRounding) {
    EXPECT_EQ(convert_price("68124.19"), 1468);
    EXPECT_EQ(convert_price("40000000"), 3);
}
TEST(Price, InvalidValues) {
    for (const auto* value : {"", "0", "-1", "NaN", "inf", "abc", " 12", "1e-30", "1e20"})
        EXPECT_THROW(convert_price(value), RateFailure);
}
TEST(Timestamp, Boundaries) {
    EXPECT_EQ(parse_timestamp("1577836800"), 1577836800);
    EXPECT_EQ(parse_timestamp("2000000000"), 2000000000);
    EXPECT_THROW(parse_timestamp("1577836799"), RateFailure);
    EXPECT_THROW(parse_timestamp("2000000001"), RateFailure);
    EXPECT_THROW(parse_timestamp("18446744073709551616"), std::invalid_argument);
    EXPECT_THROW(parse_timestamp("-1"), std::invalid_argument);
}
