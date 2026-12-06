#ifndef MINI_PRICE_H
#define MINI_PRICE_H
#include <stdint.h>
struct pair { const char *path; const char *symbol; const char *key; double units_per_coin; const char *unit; const char *invalid_rate; };
extern const struct pair BTC_USDT;
extern const struct pair ETH_USDT;
int convert_price(const struct pair *pair, const char *text, uint64_t *rate);
int parse_timestamp(const char *text, uint64_t *timestamp);
#endif
