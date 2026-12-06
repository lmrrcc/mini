use mini_rs_api::api::{AddressListResponse, PortfolioTotal};
use mini_rs_api::compute_usdt_from_sats;
use reqwest::Client;
use cherry_test_core::prelude::*;

fn postgres_integration_url(host: &str, port: u16) -> String {
    let user = std::env::var("CHERRY_TEST_MINI_DB_USER").expect("CHERRY_TEST_MINI_DB_USER");
    let password = std::env::var("CHERRY_TEST_MINI_DB_PASSWORD").expect("CHERRY_TEST_MINI_DB_PASSWORD");
    let database = std::env::var("CHERRY_TEST_MINI_DB_NAME").expect("CHERRY_TEST_MINI_DB_NAME");
    format!("postgres://{user}:{password}@{host}:{port}/{database}")
}

#[cherry_test(scope = "mini_auth", auth = "okta")]
async fn mini_project_auth_suite_register_address_rest_test(env: TestEnv) {
    let address = "bc1qxy2kgdygjrsqtzq2n0yrf2493p83kkfjhx0wlh";
    let body = serde_json::json!({ "address": address });
    let resp = env
        .project("mini")
        .service("api")?
        .post("/bitcoin/addresses")
        .json_body(&body)?
        .send()
        .await;
    resp.assert_status(201);
    let list = env
        .project("mini")
        .service("api")?
        .get("/bitcoin/addresses")
        .send()
        .await;
    list.assert_status(200);
    let payload: AddressListResponse =
        serde_json::from_str(list.response_body_text()).expect("list json");
    assert!(payload.addresses.iter().any(|entry| entry == address));
}

#[cherry_test(scope = "mini_auth")]
async fn mini_project_auth_suite_list_addresses_unauthorized_test(env: TestEnv) {
    let resp = env
        .project("mini")
        .service("api")?
        .get("/bitcoin/addresses")
        .send()
        .await;
    resp.assert_status(401);
}

#[cherry_test(scope = "mini_auth")]
async fn mini_project_auth_suite_list_addresses_invalid_bearer_test(env: TestEnv) {
    let api = env.project("mini").service("api")?;
    let base = api.url().to_string();
    let resp = Client::new()
        .get(format!("{base}/bitcoin/addresses"))
        .header("authorization", "Bearer invalid-token")
        .send()
        .await
        .expect("request");
    assert_eq!(resp.status(), 401);
}

#[cherry_test(scope = "mini_auth", auth = "okta")]
async fn mini_project_auth_suite_register_invalid_address_test(env: TestEnv) {
    let body = serde_json::json!({ "address": "not-a-valid-address" });
    let resp = env
        .project("mini")
        .service("api")?
        .post("/bitcoin/addresses")
        .json_body(&body)?
        .send()
        .await;
    resp.assert_status(400);
}

#[cherry_test(scope = "mini_auth", auth = "okta")]
async fn mini_project_auth_suite_register_duplicate_address_idempotent_test(env: TestEnv) {
    let address = "bc1qar0srrr7xfkvy5l643lydnw9re59gtzzwf5mdq";
    let body = serde_json::json!({ "address": address });
    let first = env
        .project("mini")
        .service("api")?
        .post("/bitcoin/addresses")
        .json_body(&body)?
        .send()
        .await;
    first.assert_status(201);
    let second = env
        .project("mini")
        .service("api")?
        .post("/bitcoin/addresses")
        .json_body(&body)?
        .send()
        .await;
    second.assert_status(201);
}

#[cherry_test(scope = "mini_auth", auth = "okta")]
async fn mini_project_auth_suite_register_address_conflict_test(env: TestEnv) {
    let address = "bc1qw508d6qejxtdg4y5r3zarvary0c5xw7kv8f3t0";
    let db = env.project("mini").db("db")?;
    let host = if db.host.is_empty() {
        std::env::var("CHERRY_TEST_MINI_DB_HOST").unwrap_or_else(|_| "127.0.0.1".into())
    } else {
        db.host.clone()
    };
    let port = if db.port == 0 {
        std::env::var("CHERRY_TEST_MINI_DB_PORT")
            .ok()
            .and_then(|value| value.parse().ok())
            .unwrap_or(5432)
    } else {
        db.port
    };
    let database_url = postgres_integration_url(&host, port);
    let pool = sqlx::PgPool::connect(&database_url)
        .await
        .expect("postgres connect");
    sqlx::query(
        "INSERT INTO registered_bitcoin_address (address, owner_email) VALUES ($1, $2) ON CONFLICT (address) DO NOTHING",
    )
    .bind(address)
    .bind("other@example.com")
    .execute(&pool)
    .await
    .expect("seed address");
    pool.close().await;
    let body = serde_json::json!({ "address": address });
    let resp = env
        .project("mini")
        .service("api")?
        .post("/bitcoin/addresses")
        .json_body(&body)?
        .send()
        .await;
    resp.assert_status(409);
}

#[cherry_test(scope = "mini_auth", auth = "okta")]
async fn mini_project_auth_suite_portfolio_total_test(env: TestEnv) {
    let address = "bc1qxy2kgdygjrsqtzq2n0yrf2493p83kkfjhx0wlh";
    let ts = 1_710_000_000u64;
    let body = serde_json::json!({ "address": address });
    let registered = env
        .project("mini")
        .service("api")?
        .post("/bitcoin/addresses")
        .json_body(&body)?
        .send()
        .await;
    registered.assert_status(201);
    let btc_usdt = env
        .project("mini")
        .service("mcap")?
        .get(&format!("/btc/usdt?timestamp={ts}"))
        .send()
        .await;
    btc_usdt.assert_status(200);
    let rate = btc_usdt.response_body_json()?["btc_usdt"].as_u64().unwrap();
    let total = env
        .project("mini")
        .service("api")?
        .get(&format!("/bitcoin/addresses/total?timestamp={ts}"))
        .send()
        .await;
    total.assert_status(200);
    let payload: PortfolioTotal =
        serde_json::from_str(total.response_body_text()).expect("total json");
    assert!(payload.address_count >= 1);
    assert!(payload.address_amount > 0);
    let expected = compute_usdt_from_sats(payload.address_amount, rate).expect("rate");
    assert!((payload.usdt - expected).abs() < f64::EPSILON);
}

#[cherry_test(scope = "mini_auth")]
async fn mini_project_auth_suite_portfolio_total_unauthorized_test(env: TestEnv) {
    let resp = env
        .project("mini")
        .service("api")?
        .get("/bitcoin/addresses/total")
        .send()
        .await;
    resp.assert_status(401);
}

#[cherry_test(scope = "mini_auth", auth = "okta")]
async fn mini_project_auth_suite_portfolio_total_bad_timestamp_test(env: TestEnv) {
    let resp = env
        .project("mini")
        .service("api")?
        .get("/bitcoin/addresses/total?timestamp=99999999999")
        .send()
        .await;
    resp.assert_status(400);
}
