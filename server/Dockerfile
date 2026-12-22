# syntax=docker/dockerfile:1
# Rust(Axum + SQLx) API 서버 — 멀티스테이지 빌드
# 운영 VM(1GB RAM)에서 컴파일하지 않도록 CI(GitHub Actions)에서 빌드 후 docker save/load 로 배포한다.

FROM rust:1-slim-trixie AS builder
WORKDIR /build

# 의존성 레이어 캐싱: 매니페스트만으로 먼저 빌드
COPY Cargo.toml Cargo.lock ./
RUN mkdir -p src && echo "fn main() {}" > src/main.rs && echo "" > src/lib.rs \
    && cargo build --release --locked \
    && rm -rf src

COPY src ./src
COPY migrations ./migrations
RUN touch src/main.rs src/lib.rs && cargo build --release --locked \
    && strip target/release/fridge-server

FROM debian:trixie-slim AS runtime
RUN apt-get update \
    && apt-get install -y --no-install-recommends ca-certificates tzdata \
    && rm -rf /var/lib/apt/lists/* \
    && useradd --create-home --shell /bin/sh appuser \
    && mkdir -p /app/data/media /app/releases \
    && chown -R appuser:appuser /app

WORKDIR /app
COPY --from=builder /build/target/release/fridge-server /app/fridge-server
# Phase 176: `docker compose exec api fridge-server list-users` 처럼 짧은 이름으로도 실행되게
RUN ln -s /app/fridge-server /usr/local/bin/fridge-server

ENV RUST_LOG=info,sqlx=warn,tower_http=warn \
    HOST=0.0.0.0 \
    PORT=8000

USER appuser
EXPOSE 8000

HEALTHCHECK --interval=30s --timeout=10s --start-period=15s --retries=3 \
    CMD ["/app/fridge-server", "healthcheck"]

# 기동 시 Alembic 호환 마이그레이션(최대 5회 재시도) 후 서버 시작
ENTRYPOINT ["/app/fridge-server"]
