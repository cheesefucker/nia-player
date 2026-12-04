FROM rust:1-trixie
RUN apt-get update \
    && apt-get install -y --no-install-recommends mingw-w64 nsis cmake nasm unzip curl ca-certificates \
    && rm -rf /var/lib/apt/lists/*
RUN rustup target add x86_64-pc-windows-gnu
WORKDIR /src
