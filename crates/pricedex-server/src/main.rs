use std::net::SocketAddr;
use std::sync::Arc;

use axum::{
    extract::{Path, Query, State},
    http::StatusCode,
    routing::get,
    Json, Router,
};
use pricedex_db::{seed::seed_pokemon_starter_catalog, PriceDexDb};
use pricedex_domain::{CardLanguage, GradingCompany, ItemKind};
use pricedex_pricing::{estimate_grading_roi, FxRates};
use serde::{Deserialize, Serialize};
use tower_http::cors::CorsLayer;
use tower_http::trace::TraceLayer;
use tracing_subscriber::EnvFilter;

#[derive(Clone)]
pub struct AppState {
    pub db: PriceDexDb,
    pub fx: Arc<FxRates>,
}

#[derive(Serialize)]
struct HealthResponse {
    status: &'static str,
    service: &'static str,
    version: &'static str,
}

#[derive(Deserialize)]
struct SearchQuery {
    q: Option<String>,
    limit: Option<usize>,
}

#[derive(Deserialize)]
struct RoiQuery {
    lang: Option<String>,
    company: Option<String>,
    prob10: Option<f32>,
}

pub fn build_router(state: AppState) -> Router {
    Router::new()
        .route("/health", get(health))
        .route("/api/v1/sets", get(list_sets))
        .route("/api/v1/cards", get(search_cards))
        .route("/api/v1/cards/{id}/prices", get(card_price_history))
        .route("/api/v1/cards/{id}/grading-roi", get(card_grading_roi))
        .route("/api/v1/sealed", get(list_sealed))
        .route("/api/v1/sealed/barcode/{ean}", get(lookup_sealed_barcode))
        .layer(CorsLayer::permissive())
        .layer(TraceLayer::new_for_http())
        .with_state(state)
}

async fn health() -> Json<HealthResponse> {
    Json(HealthResponse {
        status: "ok",
        service: "pricedex-server",
        version: env!("CARGO_PKG_VERSION"),
    })
}

async fn list_sets(
    State(state): State<AppState>,
) -> Result<Json<serde_json::Value>, (StatusCode, String)> {
    let sets = state
        .db
        .list_sets(None)
        .map_err(|e| (StatusCode::INTERNAL_SERVER_ERROR, e.to_string()))?;
    Ok(Json(serde_json::json!({ "sets": sets })))
}

async fn search_cards(
    State(state): State<AppState>,
    Query(params): Query<SearchQuery>,
) -> Result<Json<serde_json::Value>, (StatusCode, String)> {
    let q = params.q.unwrap_or_default();
    let limit = params.limit.unwrap_or(25).min(100);
    let cards = state
        .db
        .search_cards(&q, limit)
        .map_err(|e| (StatusCode::INTERNAL_SERVER_ERROR, e.to_string()))?;
    Ok(Json(serde_json::json!({ "cards": cards, "count": cards.len() })))
}

async fn card_price_history(
    State(state): State<AppState>,
    Path(id): Path<String>,
) -> Result<Json<serde_json::Value>, (StatusCode, String)> {
    let history = state
        .db
        .price_history(ItemKind::Card, &id, CardLanguage::Fr, None)
        .map_err(|e| (StatusCode::INTERNAL_SERVER_ERROR, e.to_string()))?;
    Ok(Json(serde_json::json!({ "card_id": id, "history": history })))
}

async fn card_grading_roi(
    State(state): State<AppState>,
    Path(id): Path<String>,
    Query(params): Query<RoiQuery>,
) -> Result<Json<serde_json::Value>, (StatusCode, String)> {
    let lang = params
        .lang
        .as_deref()
        .and_then(CardLanguage::from_str_code)
        .unwrap_or(CardLanguage::Fr);
    let company = params
        .company
        .as_deref()
        .and_then(GradingCompany::from_str_code)
        .unwrap_or(GradingCompany::Psa);
    let prob10 = params.prob10.unwrap_or(0.65);

    let roi = estimate_grading_roi(&state.db, &id, lang, company, prob10, &state.fx)
        .map_err(|e| (StatusCode::INTERNAL_SERVER_ERROR, e.to_string()))?;
    Ok(Json(serde_json::json!(roi)))
}

async fn list_sealed(
    State(state): State<AppState>,
) -> Result<Json<serde_json::Value>, (StatusCode, String)> {
    let products = state
        .db
        .list_sealed_products()
        .map_err(|e| (StatusCode::INTERNAL_SERVER_ERROR, e.to_string()))?;
    Ok(Json(serde_json::json!({ "sealed": products })))
}

async fn lookup_sealed_barcode(
    State(state): State<AppState>,
    Path(ean): Path<String>,
) -> Result<Json<serde_json::Value>, (StatusCode, String)> {
    let normalized = pricedex_vision::normalize_barcode(&ean).unwrap_or(ean);
    let found = state
        .db
        .find_sealed_by_ean(&normalized)
        .map_err(|e| (StatusCode::INTERNAL_SERVER_ERROR, e.to_string()))?;
    match found {
        Some(product) => Ok(Json(serde_json::json!({ "product": product }))),
        None => Err((StatusCode::NOT_FOUND, "sealed product not found".into())),
    }
}

#[tokio::main]
async fn main() {
    tracing_subscriber::fmt()
        .with_env_filter(EnvFilter::try_from_default_env().unwrap_or_else(|_| "info".into()))
        .init();

    let db_path = std::env::var("PRICEDEX_DB_PATH").unwrap_or_else(|_| "pricedex-server.db".into());
    let db = PriceDexDb::open_file(&db_path).expect("failed to open server SQLite database");
    seed_pokemon_starter_catalog(&db).expect("failed to seed catalog");

    let state = AppState {
        db,
        fx: Arc::new(FxRates::default()),
    };

    let app = build_router(state);
    let addr: SocketAddr = std::env::var("PRICEDEX_BIND")
        .unwrap_or_else(|_| "0.0.0.0:8080".into())
        .parse()
        .expect("invalid PRICEDEX_BIND address");

    tracing::info!("PriceDex Rust API listening on http://{addr}");
    let listener = tokio::net::TcpListener::bind(addr)
        .await
        .expect("failed to bind TCP listener");
    axum::serve(listener, app).await.expect("server error");
}
