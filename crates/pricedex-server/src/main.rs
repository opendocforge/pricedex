mod connectors;
mod sync;

use std::net::SocketAddr;
use std::sync::Arc;
use std::time::Duration;

use axum::{
    extract::{Path, Query, State},
    http::{HeaderMap, StatusCode},
    routing::{get, post},
    Json, Router,
};
use pricedex_db::{seed::seed_pokemon_starter_catalog, PriceDexDb};
use pricedex_domain::{CardLanguage, GradingCompany, ItemKind};
use pricedex_pricing::{estimate_grading_roi, FxRates};
use serde::{Deserialize, Serialize};
use sync::{AuthRequest, SyncCollectionPayload, SyncStore};
use tower_http::cors::CorsLayer;
use tower_http::trace::TraceLayer;
use tracing_subscriber::EnvFilter;

#[derive(Clone)]
pub struct AppState {
    pub db: PriceDexDb,
    pub fx: Arc<FxRates>,
    pub sync_store: SyncStore,
}

#[derive(Serialize)]
struct HealthResponse {
    status: &'static str,
    service: &'static str,
    version: &'static str,
    storage: &'static str,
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
        .route("/api/v1/sync/prices", get(export_latest_prices))
        .route("/api/v1/sync/prices/refresh", post(trigger_price_refresh))
        .route("/api/v1/auth/register", post(register))
        .route("/api/v1/auth/login", post(login))
        .route("/api/v1/sync/collection", post(sync_collection))
        .layer(CorsLayer::permissive())
        .layer(TraceLayer::new_for_http())
        .with_state(state)
}

async fn health(State(state): State<AppState>) -> Json<HealthResponse> {
    Json(HealthResponse {
        status: "ok",
        service: "pricedex-server",
        version: env!("CARGO_PKG_VERSION"),
        storage: state.sync_store.storage_kind(),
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

async fn export_latest_prices(
    State(state): State<AppState>,
) -> Result<Json<serde_json::Value>, (StatusCode, String)> {
    let cards = state
        .db
        .list_all_cards(500)
        .map_err(|e| (StatusCode::INTERNAL_SERVER_ERROR, e.to_string()))?;
    let mut quotes = Vec::new();
    for card in cards {
        if let Ok(Some(q)) = state.db.latest_price_quote(
            ItemKind::Card,
            &card.id,
            CardLanguage::Fr,
            card.default_finish,
            None,
        ) {
            quotes.push(q);
        }
    }
    Ok(Json(serde_json::json!({ "quotes": quotes, "count": quotes.len() })))
}

async fn trigger_price_refresh(
    State(state): State<AppState>,
) -> Json<serde_json::Value> {
    let refreshed = connectors::run_daily_price_refresh(&state.db).await;
    Json(serde_json::json!({ "status": "ok", "quotes_updated": refreshed }))
}

async fn register(
    State(state): State<AppState>,
    Json(req): Json<AuthRequest>,
) -> Result<Json<serde_json::Value>, (StatusCode, String)> {
    let res = state
        .sync_store
        .register(&req.email, &req.password)
        .await
        .map_err(|e| (StatusCode::BAD_REQUEST, e))?;
    Ok(Json(serde_json::json!(res)))
}

async fn login(
    State(state): State<AppState>,
    Json(req): Json<AuthRequest>,
) -> Result<Json<serde_json::Value>, (StatusCode, String)> {
    let res = state
        .sync_store
        .login(&req.email, &req.password)
        .await
        .map_err(|e| (StatusCode::UNAUTHORIZED, e))?;
    Ok(Json(serde_json::json!(res)))
}

async fn sync_collection(
    State(state): State<AppState>,
    headers: HeaderMap,
    Json(payload): Json<SyncCollectionPayload>,
) -> Result<Json<serde_json::Value>, (StatusCode, String)> {
    let token = headers
        .get("authorization")
        .and_then(|v| v.to_str().ok())
        .and_then(|s| s.strip_prefix("Bearer "))
        .ok_or_else(|| (StatusCode::UNAUTHORIZED, "missing Bearer token".into()))?;
    let result = state
        .sync_store
        .sync_collection(token, payload.entries)
        .await
        .map_err(|e| {
            let status = if e == "unauthorized" {
                StatusCode::UNAUTHORIZED
            } else {
                StatusCode::INTERNAL_SERVER_ERROR
            };
            (status, e)
        })?;
    Ok(Json(serde_json::json!(result)))
}

#[tokio::main]
async fn main() {
    tracing_subscriber::fmt()
        .with_env_filter(EnvFilter::try_from_default_env().unwrap_or_else(|_| "info".into()))
        .init();

    let db_path = std::env::var("PRICEDEX_DB_PATH").unwrap_or_else(|_| "pricedex-server.db".into());
    let db = PriceDexDb::open_file(&db_path).expect("failed to open server SQLite database");
    seed_pokemon_starter_catalog(&db).expect("failed to seed catalog");

    // Catalogue complet embarqué (image Docker) : indispensable sur les hébergeurs gratuits
    // à disque éphémère (Render Free…), où la base repart de zéro à chaque redémarrage.
    if let Ok(catalog) = std::env::var("PRICEDEX_CATALOG_PATH") {
        match db.merge_catalog_from_path(&catalog) {
            Ok(n) => tracing::info!("catalogue fusionné : {n} éléments depuis {catalog}"),
            Err(err) => tracing::warn!("catalogue introuvable ({catalog}) : {err}"),
        }
    }

    // Stockage persistant Neon Postgres si DATABASE_URL est défini, sinon secours mémoire.
    let sync_store = match std::env::var("DATABASE_URL") {
        Ok(url) if !url.trim().is_empty() => match SyncStore::connect_postgres(url.trim()).await {
            Ok(store) => {
                tracing::info!("SyncStore connecté à Postgres (Neon) — comptes & collections persistants");
                store
            }
            Err(err) => {
                tracing::error!("Impossible de se connecter à DATABASE_URL ({err}) — bascule en mémoire");
                SyncStore::default()
            }
        },
        _ => {
            tracing::warn!("DATABASE_URL absent — SyncStore en mémoire (données perdues au redémarrage)");
            SyncStore::default()
        }
    };

    // Worker de prix : rafraîchit immédiatement au démarrage (le serveur peut sortir de veille),
    // puis toutes les 6 h (le flux étant idempotent, les doublons sont ignorés).
    let worker_db = db.clone();
    tokio::spawn(async move {
        let mut interval = tokio::time::interval(Duration::from_secs(6 * 3600));
        loop {
            interval.tick().await;
            let count = connectors::run_daily_price_refresh(&worker_db).await;
            tracing::info!("Price refresh updated {count} quotes");
        }
    });

    let state = AppState {
        db,
        fx: Arc::new(FxRates::default()),
        sync_store,
    };

    let app = build_router(state);
    // Render / Koyeb / Fly injectent $PORT ; PRICEDEX_BIND reste prioritaire.
    let addr: SocketAddr = std::env::var("PRICEDEX_BIND")
        .ok()
        .or_else(|| std::env::var("PORT").ok().map(|p| format!("0.0.0.0:{p}")))
        .unwrap_or_else(|| "0.0.0.0:8080".into())
        .parse()
        .expect("invalid PRICEDEX_BIND address");

    tracing::info!("PriceDex Rust API listening on http://{addr}");
    let listener = tokio::net::TcpListener::bind(addr)
        .await
        .expect("failed to bind TCP listener");
    axum::serve(listener, app).await.expect("server error");
}

#[cfg(test)]
mod tests {
    use super::*;

    #[tokio::test]
    async fn auth_and_lww_sync_roundtrip() {
        let store = SyncStore::default();
        let auth = store
            .register("sacha@pricedex.fr", "pikachu123")
            .await
            .unwrap();
        let login = store
            .login("sacha@pricedex.fr", "pikachu123")
            .await
            .unwrap();
        assert_eq!(auth.user_id, login.user_id);

        let res = store
            .sync_collection(&login.bearer_token, vec![])
            .await
            .unwrap();
        assert_eq!(res.total_cloud_entries, 0);
        assert!(connectors::is_price_spike(10000, 18000));
        assert!(!connectors::is_price_spike(10000, 10800));
    }
}
