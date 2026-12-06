package com.cherrytest.mini.wallet.it;

import static org.assertj.core.api.Assertions.assertThat;

import com.cherrytest.common.process.ProcessEnvironment;
import com.cherrytest.junit.CherryTest;
import com.cherrytest.junit.DbEnv;
import com.cherrytest.junit.HttpRecord;
import com.cherrytest.junit.TestEnv;
import com.cherrytest.mini.wallet.domain.Wallet;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import tools.jackson.databind.JsonNode;

class WalletIT {
    private static final String ADDRESS = "bc1qxy2kgdygjrsqtzq2n0yrf2493p83kkfjhx0wlh";

    @CherryTest(scope = "mini_java_wallet")
    void mini_project_wallet_suite_get_address_value_usdt_test(TestEnv env) {
        long ts = 1_710_000_000L;
        HttpRecord btcUsdt = env.project("mini_java").service("mcap").get("/btc/usdt?timestamp=" + ts).send();
        btcUsdt.assertStatus(200);
        long rate = btcUsdt.responseBodyJson().get("btc_usdt").asLong();
        HttpRecord record = env.project("mini_java")
                .service("api")
                .get("/bitcoin/address/" + ADDRESS + "?timestamp=" + ts)
                .send();
        record.assertStatus(200);
        JsonNode body = record.responseBodyJson();
        assertThat(body.get("address").stringValue()).isEqualTo(ADDRESS);
        long amount = body.get("address_amount").asLong();
        assertThat(amount).isPositive();
        double expected = Wallet.computeUsdtFromSats(amount, rate);
        assertThat(Math.abs(body.get("usdt").asDouble() - expected)).isLessThan(Math.ulp(1.0));
    }

    @CherryTest(scope = "mini_java_wallet")
    void mini_project_wallet_suite_bad_address_returns_400_test(TestEnv env) {
        env.project("mini_java")
                .service("api")
                .get("/bitcoin/address/not-valid?timestamp=1710000000")
                .send()
                .assertStatus(400);
    }

    @CherryTest(scope = "mini_java_wallet")
    void mini_project_wallet_suite_bad_timestamp_returns_400_test(TestEnv env) {
        env.project("mini_java")
                .service("api")
                .get("/bitcoin/address/" + ADDRESS + "?timestamp=99999999999")
                .send()
                .assertStatus(400);
    }

    @CherryTest(scope = "mini_java_auth", auth = "okta_java")
    void mini_project_auth_suite_register_address_rest_test(TestEnv env) {
        env.project("mini_java")
                .service("api")
                .post("/bitcoin/addresses")
                .jsonBody(Map.of("address", ADDRESS))
                .send()
                .assertStatus(201);
        HttpRecord list = env.project("mini_java").service("api").get("/bitcoin/addresses").send();
        list.assertStatus(200);
        List<String> addresses = new ArrayList<>();
        list.responseBodyJson().get("addresses").forEach(entry -> addresses.add(entry.stringValue()));
        assertThat(addresses).contains(ADDRESS);
    }

    @CherryTest(scope = "mini_java_auth")
    void mini_project_auth_suite_list_addresses_unauthorized_test(TestEnv env) {
        env.project("mini_java").service("api").get("/bitcoin/addresses").send().assertStatus(401);
    }

    @CherryTest(scope = "mini_java_auth")
    void mini_project_auth_suite_list_addresses_invalid_bearer_test(TestEnv env)
            throws IOException, InterruptedException {
        String base = env.project("mini_java").service("api").url();
        HttpResponse<Void> response = HttpClient.newHttpClient()
                .send(
                        HttpRequest.newBuilder(URI.create(base + "/bitcoin/addresses"))
                                .header("authorization", "Bearer invalid-token")
                                .build(),
                        HttpResponse.BodyHandlers.discarding());
        assertThat(response.statusCode()).isEqualTo(401);
    }

    @CherryTest(scope = "mini_java_auth", auth = "okta_java")
    void mini_project_auth_suite_register_invalid_address_test(TestEnv env) {
        env.project("mini_java")
                .service("api")
                .post("/bitcoin/addresses")
                .jsonBody(Map.of("address", "not-a-valid-address"))
                .send()
                .assertStatus(400);
    }

    @CherryTest(scope = "mini_java_auth", auth = "okta_java")
    void mini_project_auth_suite_register_duplicate_address_idempotent_test(TestEnv env) {
        Map<String, String> body = Map.of("address", "bc1qar0srrr7xfkvy5l643lydnw9re59gtzzwf5mdq");
        env.project("mini_java").service("api").post("/bitcoin/addresses").jsonBody(body).send().assertStatus(201);
        env.project("mini_java").service("api").post("/bitcoin/addresses").jsonBody(body).send().assertStatus(201);
    }

    @CherryTest(scope = "mini_java_auth", auth = "okta_java")
    void mini_project_auth_suite_register_address_conflict_test(TestEnv env) throws SQLException {
        String address = "bc1qw508d6qejxtdg4y5r3zarvary0c5xw7kv8f3t0";
        DbEnv db = env.project("mini_java").db("db");
        String url = "jdbc:postgresql://" + (db.host().isEmpty() ? "127.0.0.1" : db.host()) + ":"
                + (db.port() == 0 ? 5432 : db.port()) + "/" + environment("CHERRY_TEST_MINI_JAVA_DB_NAME");
        try (Connection connection = DriverManager.getConnection(
                        url, environment("CHERRY_TEST_MINI_JAVA_DB_USER"), environment("CHERRY_TEST_MINI_JAVA_DB_PASSWORD"));
                PreparedStatement seed = connection.prepareStatement(
                        "INSERT INTO registered_bitcoin_address (address, owner_email) VALUES (?, ?) "
                                + "ON CONFLICT (address) DO NOTHING")) {
            seed.setString(1, address);
            seed.setString(2, "other@example.com");
            seed.executeUpdate();
        }
        env.project("mini_java")
                .service("api")
                .post("/bitcoin/addresses")
                .jsonBody(Map.of("address", address))
                .send()
                .assertStatus(409);
    }

    @CherryTest(scope = "mini_java_auth", auth = "okta_java")
    void mini_project_auth_suite_portfolio_total_test(TestEnv env) {
        long ts = 1_710_000_000L;
        env.project("mini_java")
                .service("api")
                .post("/bitcoin/addresses")
                .jsonBody(Map.of("address", ADDRESS))
                .send()
                .assertStatus(201);
        HttpRecord btcUsdt = env.project("mini_java").service("mcap").get("/btc/usdt?timestamp=" + ts).send();
        btcUsdt.assertStatus(200);
        long rate = btcUsdt.responseBodyJson().get("btc_usdt").asLong();
        HttpRecord total = env.project("mini_java")
                .service("api")
                .get("/bitcoin/addresses/total?timestamp=" + ts)
                .send();
        total.assertStatus(200);
        JsonNode body = total.responseBodyJson();
        assertThat(body.get("address_count").asLong()).isPositive();
        long amount = body.get("address_amount").asLong();
        assertThat(amount).isPositive();
        double expected = Wallet.computeUsdtFromSats(amount, rate);
        assertThat(Math.abs(body.get("usdt").asDouble() - expected)).isLessThan(Math.ulp(1.0));
    }

    @CherryTest(scope = "mini_java_auth")
    void mini_project_auth_suite_portfolio_total_unauthorized_test(TestEnv env) {
        env.project("mini_java").service("api").get("/bitcoin/addresses/total").send().assertStatus(401);
    }

    @CherryTest(scope = "mini_java_auth", auth = "okta_java")
    void mini_project_auth_suite_portfolio_total_bad_timestamp_test(TestEnv env) {
        env.project("mini_java")
                .service("api")
                .get("/bitcoin/addresses/total?timestamp=99999999999")
                .send()
                .assertStatus(400);
    }

    private static String environment(String name) {
        return Objects.requireNonNull(ProcessEnvironment.get(name), name);
    }
}
