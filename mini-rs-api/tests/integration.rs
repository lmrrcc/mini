use mini_rs_api::compute_usdt_from_sats;
use test_it_core::prelude::*;

#[test_it(scope = "mini_wallet")]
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
    let rate = price["btc_usdt"]
        .as_u64()
        .expect("mcap response must expose btc_usdt as u64");
    let record = env
        .project("mini")
        .service("api")?
        .get(&format!("/bitcoin/address/{address}?timestamp={ts}"))
        .send()
        .await;
    record.assert_status(200);
    let body = record.response_body_json()?;
    assert_eq!(body["address"], address);
    let address_amount = body["address_amount"]
        .as_u64()
        .expect("address response must expose address_amount as u64");
    assert!(address_amount > 0);
    let expected = compute_usdt_from_sats(address_amount, rate)
        .expect("usdt conversion must succeed for a nonzero rate");
    let actual = body["usdt"]
        .as_f64()
        .expect("address response must expose usdt as f64");
    assert!((actual - expected).abs() < f64::EPSILON);
}

#[test_it(scope = "mini_wallet")]
async fn mini_project_wallet_suite_bad_address_returns_422_test(env: TestEnv) {
    let resp = env
        .project("mini")
        .service("api")?
        .get("/bitcoin/address/not-valid?timestamp=1710000000")
        .send()
        .await;
    resp.assert_status(422);
}

#[test_it(scope = "mini_wallet")]
async fn mini_project_wallet_suite_bad_timestamp_returns_422_test(env: TestEnv) {
    let address = "bc1qxy2kgdygjrsqtzq2n0yrf2493p83kkfjhx0wlh";
    let resp = env
        .project("mini")
        .service("api")?
        .get(&format!("/bitcoin/address/{address}?timestamp=99999999999"))
        .send()
        .await;
    resp.assert_status(422);
}
