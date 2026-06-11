use mini_rs_api::api::RegisteredAddressList;
use test_it_core::prelude::*;

fn postgres_integration_url(host: &str, port: u16) -> String {
    let user = std::env::var("TEST_IT_MINI_DB_USER")
        .expect("TEST_IT_MINI_DB_USER must be set by the test environment");
    let password = std::env::var("TEST_IT_MINI_DB_PASSWORD")
        .expect("TEST_IT_MINI_DB_PASSWORD must be set by the test environment");
    let database = std::env::var("TEST_IT_MINI_DB_NAME")
        .expect("TEST_IT_MINI_DB_NAME must be set by the test environment");
    format!("postgres://{user}:{password}@{host}:{port}/{database}")
}

#[test_it(scope = "mini_auth", auth = "okta")]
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
    let payload: RegisteredAddressList = serde_json::from_str(list.response_body_text())
        .expect("address list response must match RegisteredAddressList schema");
    assert!(payload.addresses.iter().any(|entry| entry == address));
}

#[test_it(scope = "mini_auth")]
async fn mini_project_auth_suite_list_addresses_unauthorized_test(env: TestEnv) {
    let resp = env
        .project("mini")
        .service("api")?
        .get("/bitcoin/addresses")
        .send()
        .await;
    resp.assert_status(401);
}

#[test_it(scope = "mini_auth")]
async fn mini_project_auth_suite_list_addresses_invalid_bearer_test(env: TestEnv) {
    let resp = env
        .project("mini")
        .service("api")?
        .get("/bitcoin/addresses")
        .bearer("invalid-token")
        .send()
        .await;
    resp.assert_status(401);
}

#[test_it(scope = "mini_auth", auth = "okta")]
async fn mini_project_auth_suite_register_invalid_address_test(env: TestEnv) {
    let body = serde_json::json!({ "address": "not-a-valid-address" });
    let resp = env
        .project("mini")
        .service("api")?
        .post("/bitcoin/addresses")
        .json_body(&body)?
        .send()
        .await;
    resp.assert_status(422);
}

#[test_it(scope = "mini_auth", auth = "okta")]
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

#[test_it(scope = "mini_auth", auth = "okta")]
async fn mini_project_auth_suite_register_address_conflict_test(env: TestEnv) {
    let address = "bc1qw508d6qejxtdg4y5r3zarvary0c5xw7kv8f3t0";
    let db = env.project("mini").db("db")?;
    let host = if db.host.is_empty() {
        std::env::var("TEST_IT_MINI_DB_HOST").unwrap_or_else(|_| "127.0.0.1".into())
    } else {
        db.host.clone()
    };
    let port = if db.port == 0 {
        std::env::var("TEST_IT_MINI_DB_PORT")
            .ok()
            .and_then(|value| value.parse().ok())
            .unwrap_or(5432)
    } else {
        db.port
    };
    let database_url = postgres_integration_url(&host, port);
    let pool = sqlx::PgPool::connect(&database_url)
        .await
        .expect("postgres must be reachable for conflict seeding");
    sqlx::query(
        "INSERT INTO registered_bitcoin_address (address, owner_email) VALUES ($1, $2) ON CONFLICT (address) DO NOTHING",
    )
    .bind(address)
    .bind("other@example.com")
    .execute(&pool)
    .await
    .expect("conflict seed row must insert");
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
