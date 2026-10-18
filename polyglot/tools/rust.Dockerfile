FROM rust:1.96.0-bookworm
RUN rustup component add llvm-tools-preview && cargo install cargo-llvm-cov --version 0.6.21 --locked
RUN apt-get update && apt-get install -y --no-install-recommends curl python3 && rm -rf /var/lib/apt/lists/*
