FROM rust:1.88-bookworm AS builder
WORKDIR /build
RUN printf '%s\n' \
  '[workspace]' \
  'resolver = "2"' \
  'members = ["mini-rs-api-s3"]' \
  '' \
  '[workspace.package]' \
  'version = "0.1.0"' \
  'edition = "2021"' \
  'license = "MIT"' \
  > Cargo.toml
COPY mini-rs-api-s3 ./mini-rs-api-s3
RUN cargo build --release -p mini-rs-api-s3

FROM debian:bookworm-slim
RUN apt-get update && apt-get install -y --no-install-recommends wget && rm -rf /var/lib/apt/lists/*
COPY --from=builder /build/target/release/mini-rs-api-s3 /usr/local/bin/mini-rs-api-s3
ENV MINI_S3_API_ADDR=0.0.0.0:3200 MINI_S3_FILE=/data/mini-s3.db
VOLUME /data
EXPOSE 3200
CMD ["mini-rs-api-s3"]
