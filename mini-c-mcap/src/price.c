#include "price.h"
#include <ctype.h>
#include <errno.h>
#include <math.h>
#include <stdlib.h>
#include <string.h>

int convert_price(const char *text, uint64_t *rate) {
    if (text == NULL || *text == '\0' || rate == NULL) return 0;
    for (const char *p = text; *p; ++p) if (isspace((unsigned char)*p)) return 0;
    char *end = NULL;
    errno = 0;
    double price = strtod(text, &end);
    if (end == text || *end || !isfinite(price) || price <= 0 || errno == ERANGE) return 0;
    double converted = round(100000000.0 / price);
    if (!isfinite(converted) || converted <= 0 || converted >= (double)INT64_MAX) return 0;
    *rate = (uint64_t)converted;
    return 1;
}

int parse_timestamp(const char *text, uint64_t *timestamp) {
    if (text == NULL || *text == '\0') return 1;
    const char *start = *text == '+' ? text + 1 : text;
    if (*start == '\0') return 2;
    for (const char *p = start; *p; ++p) if (!isdigit((unsigned char)*p)) return 2;
    char *end = NULL;
    errno = 0;
    unsigned long long value = strtoull(start, &end, 10);
    if (errno == ERANGE) return 3;
    if (*end || value < 1577836800ULL || value > 2000000000ULL) return 4;
    *timestamp = (uint64_t)value;
    return 0;
}
