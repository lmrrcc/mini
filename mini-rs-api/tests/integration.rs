use mini_rs_api::{compute_fee_usdt, compute_net_usdt, compute_usdt_from_sats};
use cherry_test_core::prelude::*;

#[cherry_test(scope = "mini_wallet")]
async fn mini_project_wallet_suite_get_address_value_usdt_test(env: TestEnv) {
    let address = "bc1qxy2kgdygjrsqtzq2n0yrf2493p83kkfjhx0wlh";
    let ts = 1_710_000_000u64;

    let btc_usdt = env
        .project("mini")
        .service("mcap")?
        .get(&format!("/btc/usdt?timestamp={ts}"))
        .send()
        .await;
    btc_usdt.assert_status(200);
    let price = btc_usdt.response_body_json()?;
    let rate = price["btc_usdt"].as_u64().unwrap();

    let record = env
        .project("mini")
        .service("api")?
        .get(&format!("/bitcoin/address/{address}?timestamp={ts}"))
        .send()
        .await;
    record.assert_status(200);

    let body = record.response_body_json()?;
    assert_eq!(body["address"], address);
    let address_amount = body["address_amount"].as_u64().unwrap();
    assert!(address_amount > 0);
    let expected = compute_usdt_from_sats(address_amount, rate).expect("rate");
    let actual = body["usdt"].as_f64().unwrap();
    assert!((actual - expected).abs() < f64::EPSILON);
    let fee = body["fee_usdt"].as_f64().unwrap();
    assert!((fee - compute_fee_usdt(expected)).abs() < f64::EPSILON);
    let net = body["net_usdt"].as_f64().unwrap();
    assert!((net - compute_net_usdt(expected)).abs() < f64::EPSILON);
}

#[cherry_test(scope = "mini_wallet")]
async fn mini_project_wallet_suite_bad_address_returns_400_test(env: TestEnv) {
    let resp = env
        .project("mini")
        .service("api")?
        .get("/bitcoin/address/not-valid?timestamp=1710000000")
        .send()
        .await;
    resp.assert_status(400);
}

#[cherry_test(scope = "mini_wallet")]
async fn mini_project_wallet_suite_bad_timestamp_returns_400_test(env: TestEnv) {
    let address = "bc1qxy2kgdygjrsqtzq2n0yrf2493p83kkfjhx0wlh";
    let resp = env
        .project("mini")
        .service("api")?
        .get(&format!("/bitcoin/address/{address}?timestamp=99999999999"))
        .send()
        .await;
    resp.assert_status(400);
}
