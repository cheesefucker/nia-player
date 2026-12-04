FROM node:26-slim AS frontend
WORKDIR /build
COPY frontend/package.json frontend/package-lock.json ./
RUN npm ci
COPY frontend/ ./
RUN npm run build

FROM rust:1-trixie AS server
WORKDIR /build
COPY Cargo.toml Cargo.lock ./
COPY crates ./crates
RUN --mount=type=cache,target=/usr/local/cargo/registry \
    --mount=type=cache,target=/build/target \
    cargo build --release -p ponos-server && cp target/release/ponos-server /usr/local/bin/ponos-server

FROM debian:trixie-slim
RUN apt-get update \
    && apt-get install -y --no-install-recommends ffmpeg ca-certificates curl \
    && curl -fsSL -o /usr/local/bin/yt-dlp https://github.com/yt-dlp/yt-dlp/releases/latest/download/yt-dlp_linux \
    && chmod 755 /usr/local/bin/yt-dlp \
    && apt-get purge -y curl && apt-get autoremove -y && rm -rf /var/lib/apt/lists/*
COPY --from=denoland/deno:bin /deno /usr/local/bin/deno
COPY --from=server /usr/local/bin/ponos-server /usr/local/bin/ponos-server
COPY --from=frontend /build/dist /app/frontend/dist
ENV PONOS_MUSIC_DIR=/music \
    PONOS_DATA_DIR=/data \
    PONOS_FRONTEND_DIR=/app/frontend/dist \
    PONOS_HOST=0.0.0.0 \
    PONOS_PORT=8765 \
    HOME=/data/home \
    XDG_CACHE_HOME=/data/cache/xdg
EXPOSE 8765
CMD ["/usr/local/bin/ponos-server"]
