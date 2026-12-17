mod connectors;
mod sync;

use std::net::SocketAddr;
use std::sync::Arc;
use std::time::Duration;

use axum::{
    extract::{Path, Query, State},
    http::{header, HeaderMap, StatusCode},
    response::{Html, IntoResponse},
    routing::{get, post},
    Json, Router,
};
use pricedex_db::{seed::seed_pokemon_starter_catalog, PriceDexDb};
use pricedex_domain::{CardLanguage, GradingCompany, ItemKind};
use pricedex_pricing::{estimate_grading_roi, FxRates};
use serde::{Deserialize, Serialize};
use sync::{
    AuthRequest, GoogleAuthRequest, PublicShareRecord, PublicShareRequest, SyncCollectionPayload,
    SyncStore,
};
use tower_http::cors::CorsLayer;
use tower_http::trace::TraceLayer;
use tracing_subscriber::EnvFilter;

const LOGO_V4_PNG: &[u8] = include_bytes!("../assets/logo-128.png");
const FAVICON_V4_PNG: &[u8] = include_bytes!("../assets/favicon-48.png");

#[derive(Clone)]
pub struct AppState {
    pub db: PriceDexDb,
    pub fx: Arc<FxRates>,
    pub sync_store: SyncStore,
    /// Clients OAuth Google acceptés comme audience des jetons d'identité (vide = connexion Google désactivée).
    pub google_client_ids: Arc<Vec<String>>,
    /// Jeton exigé par les routes d'administration (aucun = routes désactivées).
    pub admin_token: Option<Arc<str>>,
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
        .route("/", get(render_home_html))
        .route("/logo.png", get(serve_logo_png))
        .route("/favicon.ico", get(serve_favicon_png))
        .route("/health", get(health))
        .route("/share/{share_id}", get(render_public_share_html))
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
        .route("/api/v1/auth/google", post(login_google))
        .route("/api/v1/sync/collection", post(sync_collection))
        .route("/api/v1/share", post(create_public_share))
        .route("/api/v1/share/{share_id}", get(get_public_share_json))
        .layer(CorsLayer::permissive())
        .layer(TraceLayer::new_for_http())
        .with_state(state)
}

async fn serve_logo_png() -> impl IntoResponse {
    (
        [
            (header::CONTENT_TYPE, "image/png"),
            (header::CACHE_CONTROL, "public, max-age=86400"),
        ],
        LOGO_V4_PNG,
    )
}

async fn serve_favicon_png() -> impl IntoResponse {
    (
        [
            (header::CONTENT_TYPE, "image/png"),
            (header::CACHE_CONTROL, "public, max-age=86400"),
        ],
        FAVICON_V4_PNG,
    )
}

async fn render_home_html(State(state): State<AppState>) -> Html<String> {
    let storage = state.sync_store.storage_kind();
    let version = env!("CARGO_PKG_VERSION");
    Html(format!(
        r#"<!doctype html><html lang="fr"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1"><title>PriceDex — Portfolio &amp; Scanner TCG</title><link rel="icon" type="image/png" href="/favicon.ico"><style>
body{{margin:0;min-height:100vh;background:radial-gradient(circle at 20% 0%,#13203d 0%,#09090B 55%);color:#FAFAFA;font-family:-apple-system,BlinkMacSystemFont,'Segoe UI',Roboto,sans-serif;display:flex;align-items:center;justify-content:center;padding:24px;box-sizing:border-box}}
.card{{max-width:560px;width:100%;background:#111115;border:1px solid #23232C;border-radius:20px;padding:32px;text-align:center;box-shadow:0 24px 64px rgba(0,0,0,.55)}}
.logo{{width:96px;height:96px;border-radius:22px;border:1px solid rgba(59,130,246,.35);box-shadow:0 12px 32px rgba(244,63,94,.22);margin-bottom:16px}}
h1{{margin:0 0 6px;font-size:30px;letter-spacing:-.5px}}
.tag{{display:inline-block;padding:4px 12px;border-radius:999px;background:rgba(52,211,153,.12);color:#34D399;border:1px solid rgba(52,211,153,.35);font-size:12px;font-weight:600;margin-bottom:14px}}
p{{color:#A1A1AA;font-size:14px;line-height:1.6;margin:0 0 22px}}
.pills{{display:flex;flex-wrap:wrap;gap:8px;justify-content:center;margin-bottom:20px}}
.pill{{background:#18181E;border:1px solid #27272A;border-radius:10px;padding:6px 12px;font-size:12px;color:#E4E4E7}}
.meta{{font-size:12px;color:#71717A}}
.meta a{{color:#60A5FA;text-decoration:none}}
</style></head><body><main class="card"><img class="logo" src="/logo.png" alt="Logo PriceDex"><h1>PriceDex</h1><div class="tag">API en ligne · v{version}</div><p>Suivi de patrimoine TCG (Pokémon FR/EN/JP, scellés, scanner caméra hors-ligne et cotes marché en temps réel).</p><div class="pills"><span class="pill">57 757+ cartes Pokémon</span><span class="pill">4 210+ produits scellés</span><span class="pill">Stockage : {storage}</span></div><div class="meta"><a href="/health">/health</a> · <a href="/api/v1/sets">/api/v1/sets</a> · <a href="/api/v1/sync/prices">/api/v1/sync/prices</a></div></main></body></html>"#
    ))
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
    headers: HeaderMap,
) -> Result<Json<serde_json::Value>, (StatusCode, String)> {
    // Route d'administration : désactivée sans PRICEDEX_ADMIN_TOKEN, réservée à son porteur sinon.
    // Le worker interne rafraîchit déjà les prix toutes les 6 h sans passer par ici.
    let Some(expected) = state.admin_token.as_deref() else {
        return Err((
            StatusCode::SERVICE_UNAVAILABLE,
            "price refresh disabled (PRICEDEX_ADMIN_TOKEN)".into(),
        ));
    };
    let provided = headers
        .get(header::AUTHORIZATION)
        .and_then(|v| v.to_str().ok())
        .and_then(|s| s.strip_prefix("Bearer "));
    if !admin_token_matches(provided, expected) {
        return Err((StatusCode::UNAUTHORIZED, "invalid admin token".into()));
    }
    let refreshed = connectors::run_daily_price_refresh(&state.db).await;
    Ok(Json(
        serde_json::json!({ "status": "ok", "quotes_updated": refreshed }),
    ))
}

/// Compare le jeton fourni au jeton d'administration en temps constant, pour que la durée
/// de la réponse ne révèle pas combien de caractères sont justes.
fn admin_token_matches(provided: Option<&str>, expected: &str) -> bool {
    let Some(provided) = provided else {
        return false;
    };
    let (provided, expected) = (provided.as_bytes(), expected.as_bytes());
    !expected.is_empty()
        && provided.len() == expected.len()
        && provided
            .iter()
            .zip(expected)
            .fold(0u8, |acc, (a, b)| acc | (a ^ b))
            == 0
}

/// Lit le jeton d'administration (`PRICEDEX_ADMIN_TOKEN`) ; absent ou vide = routes d'administration désactivées.
fn admin_token_from_env() -> Option<Arc<str>> {
    std::env::var("PRICEDEX_ADMIN_TOKEN")
        .ok()
        .map(|t| t.trim().to_string())
        .filter(|t| !t.is_empty())
        .map(Arc::from)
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

async fn login_google(
    State(state): State<AppState>,
    Json(req): Json<GoogleAuthRequest>,
) -> Result<Json<serde_json::Value>, (StatusCode, String)> {
    // Sans identifiant client OAuth déclaré, on ne peut pas vérifier l'audience du jeton :
    // la connexion Google est refusée plutôt qu'acceptée pour n'importe quelle application.
    if state.google_client_ids.is_empty() {
        return Err((
            StatusCode::SERVICE_UNAVAILABLE,
            "google login not configured (GOOGLE_CLIENT_IDS)".into(),
        ));
    }
    let token = req.id_token.trim();
    if token.is_empty() {
        return Err((StatusCode::BAD_REQUEST, "missing id_token".into()));
    }
    let client = reqwest::Client::builder()
        .timeout(Duration::from_secs(10))
        .build()
        .map_err(|e| (StatusCode::INTERNAL_SERVER_ERROR, e.to_string()))?;
    let resp = client
        .get("https://oauth2.googleapis.com/tokeninfo")
        .query(&[("id_token", token)])
        .send()
        .await
        .map_err(|e| (StatusCode::BAD_GATEWAY, format!("google verify failed: {e}")))?;
    if !resp.status().is_success() {
        return Err((StatusCode::UNAUTHORIZED, "invalid google id_token".into()));
    }
    let body: serde_json::Value = resp
        .json()
        .await
        .map_err(|e| (StatusCode::BAD_GATEWAY, e.to_string()))?;
    let email = verified_google_email(&body, &state.google_client_ids)
        .map_err(|msg| (StatusCode::UNAUTHORIZED, msg.to_string()))?;
    let res = state
        .sync_store
        .login_with_google_email(email)
        .await
        .map_err(|e| (StatusCode::INTERNAL_SERVER_ERROR, e))?;
    Ok(Json(serde_json::json!(res)))
}

/// Contrôle les champs d'un jeton d'identité Google déjà validé par `tokeninfo`
/// (signature et expiration) et renvoie l'e-mail du compte.
///
/// `tokeninfo` accepte tout jeton signé par Google, quelle que soit l'application qui l'a
/// obtenu : il faut donc vérifier que l'audience (`aud`) est bien un client OAuth de PriceDex,
/// sinon un jeton émis pour une autre application permettrait d'ouvrir le compte de son titulaire.
fn verified_google_email<'a>(
    claims: &'a serde_json::Value,
    allowed_client_ids: &[String],
) -> Result<&'a str, &'static str> {
    let aud = claims
        .get("aud")
        .and_then(|v| v.as_str())
        .unwrap_or_default();
    if !allowed_client_ids.iter().any(|id| id == aud) {
        return Err("google id_token audience not allowed");
    }
    let iss = claims
        .get("iss")
        .and_then(|v| v.as_str())
        .unwrap_or_default();
    if iss != "accounts.google.com" && iss != "https://accounts.google.com" {
        return Err("google id_token issuer not allowed");
    }
    let email = claims
        .get("email")
        .and_then(|v| v.as_str())
        .ok_or("missing email in token")?;
    let verified = claims
        .get("email_verified")
        .and_then(|v| v.as_str().map(|s| s == "true").or_else(|| v.as_bool()))
        .unwrap_or(false);
    if !verified {
        return Err("google email not verified");
    }
    Ok(email)
}

/// Lit les identifiants clients OAuth Google autorisés (Android, iOS, web…),
/// séparés par des virgules, depuis la variable d'environnement `GOOGLE_CLIENT_IDS`.
fn google_client_ids_from_env() -> Vec<String> {
    std::env::var("GOOGLE_CLIENT_IDS")
        .unwrap_or_default()
        .split(',')
        .map(str::trim)
        .filter(|id| !id.is_empty())
        .map(String::from)
        .collect()
}

async fn create_public_share(
    State(state): State<AppState>,
    Json(req): Json<PublicShareRequest>,
) -> Result<Json<serde_json::Value>, (StatusCode, String)> {
    let record = state
        .sync_store
        .create_public_share(req)
        .await
        .map_err(|e| (StatusCode::INTERNAL_SERVER_ERROR, e))?;
    let base_url = std::env::var("PRICEDEX_PUBLIC_URL")
        .unwrap_or_else(|_| "https://pricedex-api-1iqs.onrender.com".into());
    let public_url = format!("{}/share/{}", base_url.trim_end_matches('/'), record.share_id);
    Ok(Json(serde_json::json!({
        "share_id": record.share_id,
        "public_url": public_url,
        "item_count": record.items.len(),
    })))
}

async fn get_public_share_json(
    State(state): State<AppState>,
    Path(share_id): Path<String>,
) -> Result<Json<PublicShareRecord>, (StatusCode, String)> {
    let found = state
        .sync_store
        .get_public_share(&share_id)
        .await
        .map_err(|e| (StatusCode::INTERNAL_SERVER_ERROR, e))?;
    found
        .map(Json)
        .ok_or_else(|| (StatusCode::NOT_FOUND, "share not found".into()))
}

async fn render_public_share_html(
    State(state): State<AppState>,
    Path(share_id): Path<String>,
) -> Result<Html<String>, (StatusCode, String)> {
    let found = state
        .sync_store
        .get_public_share(&share_id)
        .await
        .map_err(|e| (StatusCode::INTERNAL_SERVER_ERROR, e))?;
    let Some(share) = found else {
        return Err((StatusCode::NOT_FOUND, "Lien de partage introuvable".into()));
    };

    let sym = match share.currency.as_str() {
        "USD" => "$",
        "GBP" => "£",
        "CHF" => "CHF",
        "JPY" => "¥",
        "CAD" => "CA$",
        _ => "€",
    };
    let fmt_val = |cents: i64| -> String {
        if share.currency == "JPY" {
            format!("{cents} ¥")
        } else {
            format!("{:.2} {sym}", cents as f64 / 100.0)
        }
    };

    let mut cards_html = String::new();
    for item in &share.items {
        let img = item
            .image_url
            .as_deref()
            .filter(|s| s.starts_with("https://"))
            .map(|u| {
                format!(
                    r#"<img src="{}" alt="{}" loading="lazy"/>"#,
                    html_escape(u),
                    html_escape(&item.name)
                )
            })
            .unwrap_or_else(|| r#"<div class="ph">TCG</div>"#.into());
        cards_html.push_str(&format!(
            r#"<div class="card">{img}<div class="meta"><div class="name">{}</div><div class="sub">#{} · {} · {} · ×{}</div><div class="price">{}</div></div></div>"#,
            html_escape(&item.name),
            html_escape(&item.number),
            html_escape(&item.language),
            html_escape(&item.condition),
            item.quantity,
            fmt_val(item.price_cents),
        ));
    }

    let html = format!(
        r#"<!doctype html><html lang="fr"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1"><title>{title} — PriceDex</title><link rel="icon" type="image/png" href="/favicon.ico"><style>
body{{margin:0;background:#09090B;color:#FAFAFA;font-family:-apple-system,BlinkMacSystemFont,'Segoe UI',Roboto,sans-serif;padding:20px}}
.wrap{{max-width:960px;margin:0 auto}}
.hero{{background:#111115;border:1px solid #23232C;border-radius:16px;padding:20px;margin-bottom:20px;display:flex;justify-content:space-between;align-items:center;flex-wrap:wrap;gap:12px}}
.brand{{display:flex;align-items:center;gap:14px}}
.brand-logo{{width:48px;height:48px;border-radius:12px;border:1px solid rgba(59,130,246,.35);flex-shrink:0}}
.eyebrow{{font-size:11px;letter-spacing:1.4px;text-transform:uppercase;color:#EAB308;font-weight:700}}
h1{{margin:4px 0 2px;font-size:24px}}
.owner{{color:#A1A1AA;font-size:13px}}
.total{{font-size:28px;font-weight:700;color:#34D399;font-variant-numeric:tabular-nums}}
.grid{{display:grid;grid-template-columns:repeat(auto-fill,minmax(160px,1fr));gap:12px}}
.card{{background:#111115;border:1px solid #23232C;border-radius:12px;padding:10px;display:flex;flex-direction:column;gap:8px}}
.card img,.ph{{width:100%;aspect-ratio:63/88;object-fit:cover;border-radius:8px;background:#18181E;display:flex;align-items:center;justify-content:center;color:#71717A;font-weight:700}}
.name{{font-size:13px;font-weight:600;white-space:nowrap;overflow:hidden;text-overflow:ellipsis}}
.sub{{font-size:11px;color:#A1A1AA}}
.price{{font-size:13px;font-weight:700;color:#34D399;font-variant-numeric:tabular-nums}}
footer{{text-align:center;color:#71717A;font-size:12px;margin-top:28px}}
</style></head><body><div class="wrap"><div class="hero"><div class="brand"><img class="brand-logo" src="/logo.png" alt="PriceDex"><div><div class="eyebrow">PRICEDEX · {kind}</div><h1>{title}</h1><div class="owner">Partagé par {owner} · {count} carte(s)</div></div></div><div class="total">{total}</div></div><div class="grid">{cards}</div><footer>Généré gratuitement avec PriceDex — Portfolio TCG hors-ligne</footer></div></body></html>"#,
        title = html_escape(&share.title),
        kind = html_escape(&share.kind.to_uppercase()),
        owner = html_escape(&share.owner_label),
        count = share.items.len(),
        total = fmt_val(share.total_cents),
        cards = cards_html,
    );
    Ok(Html(html))
}

fn html_escape(input: &str) -> String {
    input
        .replace('&', "&amp;")
        .replace('<', "&lt;")
        .replace('>', "&gt;")
        .replace('"', "&quot;")
        .replace('\'', "&#39;")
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

    let google_client_ids = google_client_ids_from_env();
    if google_client_ids.is_empty() {
        tracing::warn!("GOOGLE_CLIENT_IDS absent — connexion Google désactivée");
    }
    let admin_token = admin_token_from_env();
    if admin_token.is_none() {
        tracing::info!("PRICEDEX_ADMIN_TOKEN absent — rafraîchissement manuel des prix désactivé");
    }

    let state = AppState {
        db,
        fx: Arc::new(FxRates::default()),
        sync_store,
        google_client_ids: Arc::new(google_client_ids),
        admin_token,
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

    #[test]
    fn google_token_claims_require_pricedex_audience_and_google_issuer() {
        let allowed = vec!["pricedex-android.apps.googleusercontent.com".to_string()];
        let claims = |aud: &str, iss: &str, verified: serde_json::Value| {
            serde_json::json!({
                "aud": aud,
                "iss": iss,
                "email": "sacha@pricedex.fr",
                "email_verified": verified,
            })
        };

        let ok = claims(&allowed[0], "https://accounts.google.com", "true".into());
        assert_eq!(
            verified_google_email(&ok, &allowed),
            Ok("sacha@pricedex.fr")
        );
        let ok_bare_iss = claims(&allowed[0], "accounts.google.com", true.into());
        assert_eq!(
            verified_google_email(&ok_bare_iss, &allowed),
            Ok("sacha@pricedex.fr")
        );

        // Jeton valide mais émis pour une autre application : refusé.
        let other_app = claims(
            "autre-app.apps.googleusercontent.com",
            "accounts.google.com",
            "true".into(),
        );
        assert!(verified_google_email(&other_app, &allowed).is_err());
        let no_aud = serde_json::json!({ "iss": "accounts.google.com", "email": "a@b.c", "email_verified": "true" });
        assert!(verified_google_email(&no_aud, &allowed).is_err());
        // Aucun client configuré : rien n'est accepté.
        assert!(verified_google_email(&ok, &[]).is_err());

        let bad_iss = claims(&allowed[0], "https://evil.example", "true".into());
        assert!(verified_google_email(&bad_iss, &allowed).is_err());
        let unverified = claims(&allowed[0], "accounts.google.com", "false".into());
        assert!(verified_google_email(&unverified, &allowed).is_err());
    }

    #[test]
    fn admin_token_comparison() {
        let secret = "s3cr3t-admin-token";
        assert!(admin_token_matches(Some(secret), secret));
        assert!(!admin_token_matches(None, secret));
        assert!(!admin_token_matches(Some(""), secret));
        assert!(!admin_token_matches(Some("s3cr3t-admin-tokem"), secret));
        assert!(!admin_token_matches(Some("s3cr3t"), secret));
        assert!(!admin_token_matches(
            Some("s3cr3t-admin-token-plus"),
            secret
        ));
        // Un jeton attendu vide ne doit jamais ouvrir la route.
        assert!(!admin_token_matches(Some(""), ""));
    }

    fn test_state(admin_token: Option<&str>) -> AppState {
        AppState {
            db: PriceDexDb::open_in_memory().unwrap(),
            fx: Arc::new(FxRates::default()),
            sync_store: SyncStore::default(),
            google_client_ids: Arc::new(vec![]),
            admin_token: admin_token.map(Arc::from),
        }
    }

    #[tokio::test]
    async fn price_refresh_requires_admin_token() {
        let bearer = |token: &str| {
            let mut headers = HeaderMap::new();
            headers.insert(
                header::AUTHORIZATION,
                format!("Bearer {token}").parse().unwrap(),
            );
            headers
        };

        // Aucun jeton configuré : route désactivée, même avec un en-tête.
        let err = trigger_price_refresh(State(test_state(None)), bearer("x"))
            .await
            .unwrap_err();
        assert_eq!(err.0, StatusCode::SERVICE_UNAVAILABLE);

        // Jeton configuré : en-tête absent ou faux refusé.
        let state = test_state(Some("bon-jeton"));
        let err = trigger_price_refresh(State(state.clone()), HeaderMap::new())
            .await
            .unwrap_err();
        assert_eq!(err.0, StatusCode::UNAUTHORIZED);
        let err = trigger_price_refresh(State(state), bearer("mauvais-jeton"))
            .await
            .unwrap_err();
        assert_eq!(err.0, StatusCode::UNAUTHORIZED);
    }
}
