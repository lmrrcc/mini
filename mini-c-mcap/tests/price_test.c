#include "price.h"
#include <unity.h>
#include <string.h>
void setUp(void) {}
void tearDown(void) {}
static void converts_and_rounds(void) {
    uint64_t rate = 0;
    TEST_ASSERT_TRUE(convert_price("68124.19", &rate));
    TEST_ASSERT_EQUAL_UINT64(1468, rate);
    TEST_ASSERT_TRUE(convert_price("40000000", &rate));
    TEST_ASSERT_EQUAL_UINT64(3, rate);
}
static void rejects_invalid_price(void) {
    uint64_t rate;
    const char *values[] = {"0", "-1", "NaN", "Infinity", "bad", "1e300", " 10"};
    for (size_t i = 0; i < sizeof(values) / sizeof(values[0]); ++i) TEST_ASSERT_FALSE(convert_price(values[i], &rate));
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
