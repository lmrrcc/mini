package mini.prices;

import com.zaxxer.hikari.HikariDataSource;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.util.List;
import java.util.OptionalLong;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

final class Prices {
    private static final Logger LOG = LoggerFactory.getLogger(Prices.class);
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final int CLOSE_PRICE_INDEX = 4;
    private final HikariDataSource database;
    private final String upstream;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();

    Prices(HikariDataSource database, String upstream) {
        URI uri = URI.create(upstream);
        if (!List.of("http", "https").contains(uri.getScheme()) || uri.getHost() == null) {
            throw new IllegalArgumentException("invalid BINANCE_API_BASE");
        }
        this.database = database;
        this.upstream = upstream.replaceAll("/+$", "");
        try (Connection connection = database.getConnection(); Statement statement = connection.createStatement()) {
            for (Pair pair : Pair.values()) {
                statement.execute("CREATE TABLE IF NOT EXISTS " + pair.table() + " (timestamp BIGINT PRIMARY KEY, "
                        + pair.key() + " BIGINT NOT NULL)");
            }
        } catch (SQLException failure) {
            throw new IllegalStateException("failed to create the rate tables: " + failure.getMessage(), failure);
        }
    }

    long rate(Pair pair, long timestamp) {
        if (timestamp < Timestamps.EARLIEST || timestamp > Timestamps.LATEST) {
            throw new RateFailure(400, "invalid timestamp");
        }
        OptionalLong cached = cached(pair, timestamp);
        if (cached.isPresent()) {
            if (cached.getAsLong() <= 0) {
                throw new RateFailure(500, pair.invalidRate());
            }
            return cached.getAsLong();
        }
        long fetched = convert(pair, fetch(pair, timestamp));
        store(pair, timestamp, fetched);
        return fetched;
    }

    static long convert(Pair pair, String text) {
        double value;
        try {
            value = Double.parseDouble(text);
        } catch (NumberFormatException malformed) {
            throw new RateFailure(500, pair.invalidRate());
        }
        double rate = Math.floor(pair.unitsPerCoin() / value + 0.5);
        if (!Double.isFinite(value) || value <= 0 || !Double.isFinite(rate) || rate <= 0 || rate > Long.MAX_VALUE) {
            throw new RateFailure(500, pair.invalidRate());
        }
        return (long) rate;
    }

    private OptionalLong cached(Pair pair, long timestamp) {
        try (Connection connection = database.getConnection();
                PreparedStatement statement =
                        connection.prepareStatement(
                                "SELECT " + pair.key() + " FROM " + pair.table() + " WHERE timestamp = ?")) {
            statement.setLong(1, timestamp);
            try (ResultSet rows = statement.executeQuery()) {
                return rows.next() ? OptionalLong.of(rows.getLong(1)) : OptionalLong.empty();
            }
        } catch (SQLException failure) {
            LOG.error("event=storage_read_failed type={}", failure.getClass().getSimpleName());
            throw new RateFailure(503, "storage unavailable");
        }
    }

    private void store(Pair pair, long timestamp, long rate) {
        try (Connection connection = database.getConnection();
                PreparedStatement statement = connection.prepareStatement("INSERT INTO " + pair.table() + " (timestamp, "
                        + pair.key() + ") VALUES (?, ?) ON CONFLICT (timestamp) DO UPDATE SET " + pair.key()
                        + " = EXCLUDED." + pair.key())) {
            statement.setLong(1, timestamp);
            statement.setLong(2, rate);
            statement.executeUpdate();
        } catch (SQLException failure) {
            LOG.error("event=storage_write_failed type={}", failure.getClass().getSimpleName());
            throw new RateFailure(503, "storage unavailable");
        }
    }

    private String fetch(Pair pair, long timestamp) {
        try {
            URI url = URI.create(upstream + "/api/v3/klines?symbol=" + pair.symbol() + "&interval=1d&startTime="
                    + timestamp * 1000 + "&limit=1");
            HttpResponse<String> response = http.send(
                    HttpRequest.newBuilder(url).timeout(Duration.ofSeconds(10)).GET().build(),
                    HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() < 200 || response.statusCode() > 299) {
                throw new RateFailure(502, "rate upstream unavailable");
            }
            JsonNode close = JSON.readTree(response.body()).path(0).path(CLOSE_PRICE_INDEX);
            if (!close.isString()) {
                throw new RateFailure(502, "rate upstream unavailable");
            }
            return close.asString();
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new RateFailure(502, "rate upstream unavailable");
        } catch (IOException | JacksonException | IllegalArgumentException failure) {
            LOG.error("event=upstream_failed type={}", failure.getClass().getSimpleName());
            throw new RateFailure(502, "rate upstream unavailable");
        }
    }
}
