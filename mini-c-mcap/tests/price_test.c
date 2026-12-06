#include "price.h"
#include <unity.h>
#include <string.h>
void setUp(void) {}
void tearDown(void) {}
static void converts_and_rounds(void) {
    uint64_t rate = 0;
    TEST_ASSERT_TRUE(convert_price(&BTC_USDT, "68124.19", &rate));
    TEST_ASSERT_EQUAL_UINT64(1468, rate);
    TEST_ASSERT_TRUE(convert_price(&BTC_USDT, "40000000", &rate));
    TEST_ASSERT_EQUAL_UINT64(3, rate);
    TEST_ASSERT_TRUE(convert_price(&ETH_USDT, "3406.21", &rate));
    TEST_ASSERT_EQUAL_UINT64(293581, rate);
    TEST_ASSERT_TRUE(convert_price(&ETH_USDT, "400000000", &rate));
    TEST_ASSERT_EQUAL_UINT64(3, rate);
    TEST_ASSERT_EQUAL_STRING("/eth/usdt", ETH_USDT.path);
    TEST_ASSERT_EQUAL_STRING("ETHUSDT", ETH_USDT.symbol);
    TEST_ASSERT_EQUAL_STRING("eth_usdt", ETH_USDT.key);
    TEST_ASSERT_EQUAL_STRING("gwei_usdt", ETH_USDT.unit);
    TEST_ASSERT_EQUAL_STRING("invalid eth usdt rate", ETH_USDT.invalid_rate);
    TEST_ASSERT_EQUAL_STRING("invalid btc usdt rate", BTC_USDT.invalid_rate);
}
static void rejects_invalid_price(void) {
    uint64_t rate;
    const char *values[] = {"0", "-1", "NaN", "Infinity", "bad", "1e300", " 10"};
    for (size_t i = 0; i < sizeof(values) / sizeof(values[0]); ++i) {
        TEST_ASSERT_FALSE(convert_price(&BTC_USDT, values[i], &rate));
        TEST_ASSERT_FALSE(convert_price(&ETH_USDT, values[i], &rate));
    }
}
static void timestamp_boundaries(void) {
    uint64_t timestamp;
    TEST_ASSERT_EQUAL_INT(0, parse_timestamp("1577836800", &timestamp));
    TEST_ASSERT_EQUAL_INT(0, parse_timestamp("2000000000", &timestamp));
    TEST_ASSERT_EQUAL_INT(4, parse_timestamp("2000000001", &timestamp));
    TEST_ASSERT_EQUAL_INT(2, parse_timestamp("-1", &timestamp));
    TEST_ASSERT_EQUAL_INT(3, parse_timestamp("18446744073709551616", &timestamp));
}
int main(int argc, char **argv) {
    UNITY_BEGIN();
    if (argc < 2 || !strcmp(argv[1], "convert")) RUN_TEST(converts_and_rounds);
    if (argc < 2 || !strcmp(argv[1], "invalid")) RUN_TEST(rejects_invalid_price);
    if (argc < 2 || !strcmp(argv[1], "timestamp")) RUN_TEST(timestamp_boundaries);
    return UNITY_END();
}
