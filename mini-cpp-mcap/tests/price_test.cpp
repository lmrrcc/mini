#include "price.hpp"
#include <gtest/gtest.h>

TEST(Price, ConversionAndRounding) {
    EXPECT_EQ(convert_price(BTC_USDT, "68124.19"), 1468);
    EXPECT_EQ(convert_price(BTC_USDT, "40000000"), 3);
}
TEST(Price, EtherInGweiPerUsdt) {
    EXPECT_EQ(convert_price(ETH_USDT, "3406.21"), 293581);
    EXPECT_EQ(convert_price(ETH_USDT, "400000000"), 3);
    EXPECT_STREQ(ETH_USDT.path, "/eth/usdt");
    EXPECT_STREQ(ETH_USDT.symbol, "ETHUSDT");
    EXPECT_STREQ(ETH_USDT.key, "eth_usdt");
    EXPECT_STREQ(ETH_USDT.unit, "gwei_usdt");
}
TEST(Price, InvalidValues) {
    for (const auto* value : {"", "0", "-1", "NaN", "inf", "abc", " 12", "1e-30", "1e20"})
    {
        EXPECT_THROW(convert_price(BTC_USDT, value), RateFailure);
        try {
            convert_price(ETH_USDT, value);
            ADD_FAILURE() << value;
        } catch (const RateFailure& failure) {
            EXPECT_EQ(failure.status, 500);
            EXPECT_STREQ(failure.what(), "invalid eth usdt rate");
        }
    }
}
TEST(Timestamp, Boundaries) {
    EXPECT_EQ(parse_timestamp("1577836800"), 1577836800);
    EXPECT_EQ(parse_timestamp("2000000000"), 2000000000);
    EXPECT_THROW(parse_timestamp("1577836799"), RateFailure);
    EXPECT_THROW(parse_timestamp("2000000001"), RateFailure);
    EXPECT_THROW(parse_timestamp("18446744073709551616"), std::invalid_argument);
    EXPECT_THROW(parse_timestamp("-1"), std::invalid_argument);
}
