FROM debian:bookworm-slim
RUN apt-get update && apt-get install -y --no-install-recommends clang llvm cmake ninja-build ca-certificates git libpq-dev libcurl4-openssl-dev libcivetweb-dev libcjson-dev libcpp-httplib-dev nlohmann-json3-dev libgtest-dev curl python3 && rm -rf /var/lib/apt/lists/*
ENV CC=clang CXX=clang++
RUN apt-get update && apt-get install -y --no-install-recommends make libclang-rt-14-dev && rm -rf /var/lib/apt/lists/*
