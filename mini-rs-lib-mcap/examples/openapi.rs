fn main() -> Result<(), Box<dyn std::error::Error>> {
    serde_json::to_writer_pretty(std::io::stdout().lock(), &mini_rs_lib_mcap::api::openapi_document())?;
    Ok(())
}
