#include "price.h"
#include <civetweb.h>
#include <cJSON.h>
#include <curl/curl.h>
#include <libpq-fe.h>
#include <signal.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <time.h>
#include <inttypes.h>

static volatile sig_atomic_t stopping = 0;
static const char *database_url;
static const char *upstream;
static const char *openapi;

struct buffer { char *data; size_t length; };

static void stop_server(int signal_number) { stopping = signal_number; }

static size_t receive_body(char *ptr, size_t size, size_t count, void *user) {
    struct buffer *buffer = user;
    if (size != 0 && count > 1048576 / size) return 0;
    size_t length = size * count;
    if (buffer->length + length > 1048576) return 0;
    char *data = realloc(buffer->data, buffer->length + length + 1);
    if (!data) return 0;
    buffer->data = data;
    memcpy(data + buffer->length, ptr, length);
    buffer->length += length;
    data[buffer->length] = 0;
    return length;
}

static int respond(struct mg_connection *connection, int status, const char *type, const char *body) {
    const char *https = getenv("HTTPS");
    const char *hsts = https && (!strcmp(https, "1") || !strcmp(https, "true")) ? "Strict-Transport-Security: max-age=31536000; includeSubDomains\r\n" : "";
    mg_printf(connection, "HTTP/1.1 %d %s\r\nContent-Type: %s\r\nContent-Length: %zu\r\nX-Content-Type-Options: nosniff\r\nX-Frame-Options: DENY\r\nReferrer-Policy: no-referrer\r\nContent-Security-Policy: default-src 'none'\r\n%sConnection: close\r\n\r\n", status, mg_get_response_code_text(connection, status), type, strlen(body), hsts);
    if (strcmp(mg_get_request_info(connection)->request_method, "HEAD")) mg_write(connection, body, strlen(body));
    return status;
}

static int failure(struct mg_connection *connection, const struct pair *pair, int status) {
    const char *message = status == 400 ? "invalid timestamp" : status == 500 ? pair->invalid_rate : status == 503 ? "storage unavailable" : "rate upstream unavailable";
    char body[128];
    snprintf(body, sizeof(body), "{\"error\":\"%s\"}", message);
    if (status >= 500) fprintf(stderr, "{\"event\":\"request_failed\",\"status\":%d}\n", status);
    return respond(connection, status, "application/json", body);
}

static int query_failure(struct mg_connection *connection, const char *message) {
    char body[256];
    snprintf(body, sizeof(body), "Failed to deserialize query string: %s", message);
    return respond(connection, 400, "text/plain; charset=utf-8", body);
}

static int fetch_rate(const struct pair *pair, uint64_t timestamp, uint64_t *rate) {
    CURL *curl = curl_easy_init();
    if (!curl) return 502;
    char url[4096];
    int length = snprintf(url, sizeof(url), "%s/api/v3/klines?symbol=%s&interval=1d&startTime=%" PRIu64 "&limit=1", upstream, pair->symbol, timestamp * 1000);
    if (length < 0 || (size_t)length >= sizeof(url)) { curl_easy_cleanup(curl); return 502; }
    struct buffer body = {NULL, 0};
    curl_easy_setopt(curl, CURLOPT_URL, url);
    curl_easy_setopt(curl, CURLOPT_TIMEOUT, 10L);
    curl_easy_setopt(curl, CURLOPT_CONNECTTIMEOUT, 5L);
    curl_easy_setopt(curl, CURLOPT_NOSIGNAL, 1L);
    curl_easy_setopt(curl, CURLOPT_WRITEFUNCTION, receive_body);
    curl_easy_setopt(curl, CURLOPT_WRITEDATA, &body);
    CURLcode outcome = curl_easy_perform(curl);
    long status = 0;
    curl_easy_getinfo(curl, CURLINFO_RESPONSE_CODE, &status);
    curl_easy_cleanup(curl);
    if (outcome != CURLE_OK || status < 200 || status >= 300) { free(body.data); return 502; }
    cJSON *json = body.data ? cJSON_Parse(body.data) : NULL;
    free(body.data);
    cJSON *close = cJSON_GetArrayItem(cJSON_GetArrayItem(json, 0), 4);
    if (!cJSON_IsString(close)) { cJSON_Delete(json); return 502; }
    int valid = convert_price(pair, close->valuestring, rate);
    cJSON_Delete(json);
    return valid ? 200 : 500;
}

static int load_rate(const struct pair *pair, uint64_t timestamp, uint64_t *rate) {
    PGconn *database = PQconnectdb(database_url);
    if (PQstatus(database) != CONNECTION_OK) { PQfinish(database); return 503; }
    char select[128];
    snprintf(select, sizeof(select), "SELECT %s FROM %s_rate WHERE timestamp = $1", pair->key, pair->key);
    char upsert[256];
    snprintf(upsert, sizeof(upsert), "INSERT INTO %s_rate (timestamp, %s) VALUES ($1, $2) ON CONFLICT (timestamp) DO UPDATE SET %s = EXCLUDED.%s", pair->key, pair->key, pair->key, pair->key);
    char key[32];
    snprintf(key, sizeof(key), "%" PRIu64, timestamp);
    const char *params[] = {key};
    PGresult *rows = PQexecParams(database, select, 1, NULL, params, NULL, NULL, 0);
    if (PQresultStatus(rows) != PGRES_TUPLES_OK) { PQclear(rows); PQfinish(database); return 503; }
    if (PQntuples(rows) > 0) {
        const char *value = PQgetvalue(rows, 0, 0);
        int invalid = *value == '-' || *value == '0';
        *rate = strtoull(value, NULL, 10);
        PQclear(rows); PQfinish(database);
        return invalid ? 500 : 200;
    }
    PQclear(rows);
    int status = fetch_rate(pair, timestamp, rate);
    if (status != 200) { PQfinish(database); return status; }
    char value[32];
    snprintf(value, sizeof(value), "%" PRIu64, *rate);
    const char *insert[] = {key, value};
    rows = PQexecParams(database, upsert, 2, NULL, insert, NULL, NULL, 0);
    status = PQresultStatus(rows) == PGRES_COMMAND_OK ? 200 : 503;
    PQclear(rows); PQfinish(database);
    return status;
}

static int handler(struct mg_connection *connection, void *data) {
    (void)data;
    const struct mg_request_info *request = mg_get_request_info(connection);
    if (strcmp(request->request_method, "GET") && strcmp(request->request_method, "HEAD")) return respond(connection, 405, "text/plain", "");
    if (!strcmp(request->local_uri, "/health")) return respond(connection, 200, "application/json", "{\"status\":\"ok\"}");
    if (!strcmp(request->local_uri, "/api-docs/openapi.json")) return respond(connection, 200, "application/json", openapi);
    const struct pair *pair = !strcmp(request->local_uri, BTC_USDT.path) ? &BTC_USDT : !strcmp(request->local_uri, ETH_USDT.path) ? &ETH_USDT : NULL;
    if (!pair) return respond(connection, 404, "text/plain", "");
    const char *query = request->query_string ? request->query_string : "";
    unsigned matches = 0;
    char value[256] = "";
    int count = 0;
    for (const char *part = query; *part;) {
        const char *end = strchr(part, '&');
        if (!end) end = part + strlen(part);
        const char *equal = memchr(part, '=', (size_t)(end - part));
        const char *key_end = equal ? equal : end;
        char key[128];
        int decoded = mg_url_decode(part, (int)(key_end - part), key, sizeof(key), 1);
        if (decoded >= 0 && !strcmp(key, "timestamp")) {
            ++matches;
            const char *start = equal ? equal + 1 : end;
            count = mg_url_decode(start, (int)(end - start), value, sizeof(value), 1);
        }
        part = *end ? end + 1 : end;
    }
    if (!matches) return query_failure(connection, "missing field `timestamp`");
    if (matches > 1) return query_failure(connection, "duplicate field `timestamp`");
    if (count < 0) return query_failure(connection, "timestamp: number too large to fit in target type");
    uint64_t timestamp = 0;
    int error = parse_timestamp(value, &timestamp);
    if (error == 1) return query_failure(connection, "timestamp: cannot parse integer from empty string");
    if (error == 2) return query_failure(connection, "timestamp: invalid digit found in string");
    if (error == 3) return query_failure(connection, "timestamp: number too large to fit in target type");
    if (error) return failure(connection, pair, 400);
    uint64_t rate = 0;
    int status = load_rate(pair, timestamp, &rate);
    if (status != 200) return failure(connection, pair, status);
    char body[192];
    snprintf(body, sizeof(body), "{\"timestamp\":%" PRIu64 ",\"%s\":%" PRIu64 ",\"unit\":\"%s\"}", timestamp, pair->key, rate, pair->unit);
    return respond(connection, 200, "application/json", body);
}

int main(void) {
    database_url = getenv("DATABASE_URL");
    upstream = getenv("BINANCE_API_BASE");
    const char *spec = getenv("OPENAPI_PATH");
    if (!database_url || !upstream || !spec || (strncmp(upstream, "http://", 7) && strncmp(upstream, "https://", 8))) { fprintf(stderr, "{\"event\":\"invalid_configuration\"}\n"); return 1; }
    FILE *file = fopen(spec, "rb");
    if (!file) return 1;
    struct buffer document = {NULL, 0};
    char chunk[4096];
    size_t count;
    while ((count = fread(chunk, 1, sizeof(chunk), file)) > 0) if (receive_body(chunk, 1, count, &document) != count) { fclose(file); free(document.data); return 1; }
    fclose(file);
    openapi = document.data;
    if (!openapi) return 1;
    PGconn *database = PQconnectdb(database_url);
    const struct pair *pairs[] = {&BTC_USDT, &ETH_USDT};
    int ready = 1;
    for (size_t i = 0; i < sizeof(pairs) / sizeof(pairs[0]); ++i) {
        char create[160];
        snprintf(create, sizeof(create), "CREATE TABLE IF NOT EXISTS %s_rate (timestamp BIGINT PRIMARY KEY, %s BIGINT NOT NULL)", pairs[i]->key, pairs[i]->key);
        PGresult *schema = PQexec(database, create);
        ready = ready && PQresultStatus(schema) == PGRES_COMMAND_OK;
        PQclear(schema);
    }
    PQfinish(database);
    if (!ready) { free(document.data); return 1; }
    if (curl_global_init(CURL_GLOBAL_DEFAULT) != CURLE_OK) { free(document.data); return 1; }
    const char *port = getenv("PORT");
    const char *options[] = {"listening_ports", port ? port : "3001", "num_threads", "4", NULL};
    mg_init_library(0);
    struct mg_context *server = mg_start(NULL, NULL, options);
    if (!server) { curl_global_cleanup(); free(document.data); mg_exit_library(); return 1; }
    mg_set_request_handler(server, "/", handler, NULL);
    signal(SIGTERM, stop_server); signal(SIGINT, stop_server);
    while (!stopping) { struct timespec delay = {0, 100000000}; nanosleep(&delay, NULL); }
    mg_stop(server); mg_exit_library(); curl_global_cleanup(); free(document.data);
    return 0;
}
