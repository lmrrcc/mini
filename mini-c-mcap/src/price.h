#ifndef MINI_PRICE_H
#define MINI_PRICE_H
#include <stdint.h>
int convert_price(const char *text, uint64_t *rate);
int parse_timestamp(const char *text, uint64_t *timestamp);
#endif
