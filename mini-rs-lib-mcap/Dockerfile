FROM rust:1.88-bookworm AS builder
WORKDIR /build
RUN printf '%s\n' \
  '[workspace]' \
  'resolver = "2"' \
  'members = ["mini-rs-lib-mcap"]' \
  '' \
  '[workspace.package]' \
  'version = "0.1.0"' \
  'edition = "2021"' \
  'license = "MIT"' \
  > Cargo.toml
COPY mini-rs-lib-mcap ./mini-rs-lib-mcap
RUN cargo build --release -p mini-rs-lib-mcap

FROM debian:bookworm-slim
RUN apt-get update && apt-get install -y --no-install-recommends ca-certificates wget && rm -rf /var/lib/apt/lists/*
COPY --from=builder /build/target/release/mini-rs-lib-mcap /usr/local/bin/mini-rs-lib-mcap
ENV MINI_RUST_LIB_MCAP_ADDR=0.0.0.0:3001
EXPOSE 3001
CMD ["mini-rs-lib-mcap"]
