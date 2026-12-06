#include "price.hpp"
#include <httplib.h>
#include <nlohmann/json.hpp>
#include <libpq-fe.h>
#include <curl/curl.h>
#include <csignal>
#include <cstdlib>
#include <fstream>
#include <iostream>
#include <memory>
#include <thread>

using Json = nlohmann::json;
using Database = std::unique_ptr<PGconn, decltype(&PQfinish)>;
using Rows = std::unique_ptr<PGresult, decltype(&PQclear)>;
static volatile std::sig_atomic_t stopping = 0;
static void stop_server(int signal) { stopping = signal; }

static std::string required(const char* name) {
    const char* value = std::getenv(name);
    if (!value || !*value) throw std::runtime_error(std::string("missing configuration: ") + name);
    return value;
}

static size_t receive(char* bytes, size_t size, size_t count, void* context) {
    auto& body = *static_cast<std::string*>(context);
    if (size && count > 1048576 / size) return 0;
    const auto length = size * count;
    if (body.size() + length > 1048576) return 0;
    try { body.append(bytes, length); } catch (...) { return 0; }
    return length;
}

class Prices {
    std::string database_url;
    std::string upstream;
    Database connect() const {
        Database db(PQconnectdb(database_url.c_str()), PQfinish);
        if (!db || PQstatus(db.get()) != CONNECTION_OK) throw RateFailure(503, "storage unavailable");
        return db;
    }
    static Rows query(PGconn* db, const char* sql, const std::vector<std::string>& args, ExecStatusType expected) {
        std::vector<const char*> values;
        for (const auto& arg : args) values.push_back(arg.c_str());
        Rows rows(PQexecParams(db, sql, static_cast<int>(values.size()), nullptr, values.data(), nullptr, nullptr, 0), PQclear);
        if (!rows || PQresultStatus(rows.get()) != expected) throw RateFailure(503, "storage unavailable");
        return rows;
    }
    std::uint64_t fetch(const Pair& pair, std::uint64_t timestamp) const {
        std::unique_ptr<CURL, decltype(&curl_easy_cleanup)> client(curl_easy_init(), curl_easy_cleanup);
        if (!client) throw RateFailure(502, "rate upstream unavailable");
        auto url = upstream + "/api/v3/klines?symbol=" + pair.symbol + "&interval=1d&startTime=" + std::to_string(timestamp * 1000) + "&limit=1";
        std::string body;
        curl_easy_setopt(client.get(), CURLOPT_URL, url.c_str());
        curl_easy_setopt(client.get(), CURLOPT_TIMEOUT, 10L);
        curl_easy_setopt(client.get(), CURLOPT_CONNECTTIMEOUT, 5L);
        curl_easy_setopt(client.get(), CURLOPT_NOSIGNAL, 1L);
        curl_easy_setopt(client.get(), CURLOPT_WRITEFUNCTION, receive);
        curl_easy_setopt(client.get(), CURLOPT_WRITEDATA, &body);
        auto outcome = curl_easy_perform(client.get());
        long status = 0;
        curl_easy_getinfo(client.get(), CURLINFO_RESPONSE_CODE, &status);
        if (outcome != CURLE_OK || status < 200 || status >= 300) throw RateFailure(502, "rate upstream unavailable");
        std::string close;
        try { close = Json::parse(body).at(0).at(4).get<std::string>(); }
        catch (const Json::exception&) { throw RateFailure(502, "rate upstream unavailable"); }
        return convert_price(pair, close);
    }
public:
    Prices() : database_url(required("DATABASE_URL")), upstream(required("BINANCE_API_BASE")) {
        if (!upstream.starts_with("http://") && !upstream.starts_with("https://")) throw std::runtime_error("invalid upstream URL");
        auto db = connect();
        for (const auto& pair : {BTC_USDT, ETH_USDT}) {
            const std::string key = pair.key;
            query(db.get(), ("CREATE TABLE IF NOT EXISTS " + key + "_rate (timestamp BIGINT PRIMARY KEY, " + key + " BIGINT NOT NULL)").c_str(), {}, PGRES_COMMAND_OK);
        }
    }
    std::uint64_t rate(const Pair& pair, std::uint64_t timestamp) const {
        auto db = connect();
        auto key = std::to_string(timestamp);
        const std::string column = pair.key;
        auto rows = query(db.get(), ("SELECT " + column + " FROM " + column + "_rate WHERE timestamp = $1").c_str(), {key}, PGRES_TUPLES_OK);
        if (PQntuples(rows.get()) > 0) {
            const auto cached = std::stoll(PQgetvalue(rows.get(), 0, 0));
            if (cached <= 0) throw RateFailure(500, pair.invalid_rate);
            return static_cast<std::uint64_t>(cached);
        }
        auto result = fetch(pair, timestamp);
        query(db.get(), ("INSERT INTO " + column + "_rate (timestamp, " + column + ") VALUES ($1, $2) ON CONFLICT (timestamp) DO UPDATE SET " + column + " = EXCLUDED." + column).c_str(), {key, std::to_string(result)}, PGRES_COMMAND_OK);
        return result;
    }
};

int main() {
    try {
        if (curl_global_init(CURL_GLOBAL_DEFAULT) != CURLE_OK) throw std::runtime_error("HTTP initialization failed");
        Prices prices;
        std::ifstream file(required("OPENAPI_PATH"));
        if (!file) throw std::runtime_error("OpenAPI document unavailable");
        auto openapi = Json::parse(file).dump();
        httplib::Server server;
        server.set_default_headers({{"X-Content-Type-Options", "nosniff"}, {"X-Frame-Options", "DENY"}, {"Referrer-Policy", "no-referrer"}, {"Content-Security-Policy", "default-src 'none'"}});
        const char* https = std::getenv("HTTPS");
        server.set_post_routing_handler([https](const auto&, auto& response) {
            if (https && (std::string(https) == "1" || std::string(https) == "true")) response.set_header("Strict-Transport-Security", "max-age=31536000; includeSubDomains");
        });
        server.Get("/health", [](const auto&, auto& response) { response.set_content("{\"status\":\"ok\"}", "application/json"); });
        server.Get("/api-docs/openapi.json", [&openapi](const auto&, auto& response) { response.set_content(openapi, "application/json"); });
        for (const auto& pair : {BTC_USDT, ETH_USDT}) server.Get(pair.path, [&prices, pair](const auto& request, auto& response) {
            try {
                auto count = request.get_param_value_count("timestamp");
                if (!count) throw std::invalid_argument("missing field `timestamp`");
                if (count > 1) throw std::invalid_argument("duplicate field `timestamp`");
                auto timestamp = parse_timestamp(request.get_param_value("timestamp"));
                response.set_content(Json{{"timestamp", timestamp}, {pair.key, prices.rate(pair, timestamp)}, {"unit", pair.unit}}.dump(), "application/json");
            } catch (const std::invalid_argument& error) {
                response.status = 400;
                response.set_content(std::string("Failed to deserialize query string: ") + error.what(), "text/plain; charset=utf-8");
            } catch (const RateFailure& error) {
                response.status = error.status;
                response.set_content(Json{{"error", error.what()}}.dump(), "application/json");
                if (error.status >= 500) std::cerr << Json{{"event", "request_failed"}, {"status", error.status}}.dump() << '\n';
            }
        });
        server.set_exception_handler([](const auto&, auto& response, std::exception_ptr) {
            std::cerr << "{\"event\":\"unexpected_request_failure\"}\n";
            response.status = 500;
            response.set_content("{\"error\":\"internal error\"}", "application/json");
        });
        const char* port = std::getenv("PORT");
        if (!server.bind_to_port("0.0.0.0", port ? std::stoi(port) : 3001)) throw std::runtime_error("port unavailable");
        std::signal(SIGTERM, stop_server);
        std::signal(SIGINT, stop_server);
        std::thread shutdown([&server] {
            while (!stopping) std::this_thread::sleep_for(std::chrono::milliseconds(100));
            server.stop();
        });
        const bool served = server.listen_after_bind();
        stopping = 1;
        shutdown.join();
        curl_global_cleanup();
        return served ? 0 : 1;
    } catch (const std::exception&) {
        std::cerr << "{\"event\":\"startup_failed\"}\n";
        curl_global_cleanup();
        return 1;
    }
}
