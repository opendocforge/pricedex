# Image du serveur Pépite (API Axum + worker de prix).
# Compatible hébergeurs gratuits : Render Free, Koyeb, Fly.io, Oracle Cloud Always Free.
FROM rust:1-bookworm AS build
WORKDIR /src
COPY . .
# Catalogue des cartes : copie du dépôt si présente, sinon branche « catalogue » (empreinte vérifiée).
RUN scripts/fetch-catalog.sh --out /src/pricedex-catalog.db
RUN cargo build --release -p pricedex-server

FROM debian:bookworm-slim
RUN apt-get update && apt-get install -y --no-install-recommends ca-certificates \
    && rm -rf /var/lib/apt/lists/*
WORKDIR /app
COPY --from=build /src/target/release/pricedex-server /usr/local/bin/pricedex-server
COPY --from=build /src/pricedex-catalog.db /app/pricedex-catalog.db
ENV PRICEDEX_DB_PATH=/data/pricedex-server.db \
    PRICEDEX_CATALOG_PATH=/app/pricedex-catalog.db \
    RUST_LOG=info
RUN mkdir -p /data
EXPOSE 8080
CMD ["pricedex-server"]
