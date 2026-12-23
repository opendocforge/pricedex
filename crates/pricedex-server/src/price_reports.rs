//! Signalements d'erreurs de prix envoyés par l'app, sans compte ni donnée personnelle, et la page
//! d'administration où les lire (`/admin/price-reports`, protégée par `PRICEDEX_ADMIN_TOKEN`).

use std::collections::BTreeSet;

use axum::{
    extract::{Form, State},
    http::{HeaderMap, StatusCode},
    response::Response,
    routing::{get, post},
    Json, Router,
};
use chrono::{DateTime, Duration, Utc};
use serde::Deserialize;
use sqlx::{PgPool, Row};
use uuid::Uuid;

use crate::account_pages::{error_box, page, throttled};
use crate::auth::client_ip;
use crate::sync::SyncStore;
use crate::{admin_token_matches, check_ip_limit, html_escape, too_many_attempts, ApiError, AppState};

/// Au-delà, plus rien n'est accepté : un envoi en masse ne doit ni remplir la base, ni chasser les
/// signalements déjà reçus.
const MAX_STORED: i64 = 5_000;
/// Durée de conservation (annoncée dans `PRIVACY.md`).
const KEEP_DAYS: i64 = 365;
const MAX_COMMENT_CHARS: usize = 500;
/// Un million d'euros : au-delà, c'est une faute de frappe.
const MAX_CENTS: i64 = 100_000_000;
const FULL: &str = "too many price reports";

pub fn routes() -> Router<AppState> {
    Router::new()
        .route("/api/v1/price-reports", post(receive))
        .route("/admin/price-reports", get(login_page).post(admin_page))
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum Reason {
    TooHigh,
    TooLow,
    /// Le prix est celui d'une autre carte, version ou langue.
    WrongItem,
    Other,
}

impl Reason {
    fn as_str(self) -> &'static str {
        match self {
            Self::TooHigh => "too_high",
            Self::TooLow => "too_low",
            Self::WrongItem => "wrong_item",
            Self::Other => "other",
        }
    }

    fn label(code: &str) -> &'static str {
        match code {
            "too_high" => "trop élevé",
            "too_low" => "trop bas",
            "wrong_item" => "prix d'une autre carte",
            _ => "autre",
        }
    }
}

/// Ce que l'app envoie. Rien n'y désigne la personne.
#[derive(Debug, Clone, Deserialize)]
pub struct PriceReport {
    /// Tiré au sort par l'app : un envoi répété n'est compté qu'une fois.
    id: Uuid,
    item_kind: String,
    catalog_id: String,
    #[serde(default)]
    name: String,
    reason: Reason,
    #[serde(default)]
    shown_cents: Option<i64>,
    #[serde(default)]
    expected_cents: Option<i64>,
    #[serde(default)]
    source: Option<String>,
    #[serde(default)]
    recorded_at: Option<String>,
    #[serde(default)]
    comment: Option<String>,
    #[serde(default)]
    app: String,
}

/// Texte libre : espaces rognés, caractères de contrôle retirés, longueur bornée.
fn clean(text: &str, max: usize) -> String {
    let kept: String = text.trim().chars().map(|c| if c.is_control() { ' ' } else { c }).take(max).collect();
    kept.trim_end().to_string()
}

fn clean_option(text: Option<&str>, max: usize) -> Option<String> {
    text.map(|t| clean(t, max)).filter(|t| !t.is_empty())
}

impl PriceReport {
    fn checked(self) -> Result<Self, &'static str> {
        if !matches!(self.item_kind.as_str(), "card" | "sealed") {
            return Err("invalid item kind");
        }
        let id_ok = (1..=64).contains(&self.catalog_id.len()) && self.catalog_id.chars().all(|c| c.is_ascii_graphic());
        if !id_ok {
            return Err("invalid catalog id");
        }
        let price = |cents: Option<i64>| cents.filter(|c| (1..=MAX_CENTS).contains(c));
        Ok(Self {
            name: clean(&self.name, 120),
            shown_cents: price(self.shown_cents),
            expected_cents: price(self.expected_cents),
            source: clean_option(self.source.as_deref(), 40),
            recorded_at: clean_option(self.recorded_at.as_deref(), 40),
            comment: clean_option(self.comment.as_deref(), MAX_COMMENT_CHARS),
            app: clean(&self.app, 40),
            ..self
        })
    }
}

/// Un signalement gardé, avec sa date de réception.
#[derive(Debug, Clone)]
pub struct StoredReport {
    item_kind: String,
    catalog_id: String,
    name: String,
    reason: String,
    shown_cents: Option<i64>,
    expected_cents: Option<i64>,
    source: Option<String>,
    recorded_at: Option<String>,
    comment: Option<String>,
    app: String,
    created_at: DateTime<Utc>,
}

pub async fn init_schema(pool: &PgPool) -> Result<(), sqlx::Error> {
    sqlx::query(
        r#"
        CREATE TABLE IF NOT EXISTS price_reports (
            report_id TEXT PRIMARY KEY,
            item_kind TEXT NOT NULL,
            catalog_id TEXT NOT NULL,
            name TEXT NOT NULL,
            reason TEXT NOT NULL,
            shown_cents BIGINT,
            expected_cents BIGINT,
            source TEXT,
            recorded_at TEXT,
            comment TEXT,
            app TEXT NOT NULL,
            created_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
        )
        "#,
    )
    .execute(pool)
    .await?;
    Ok(())
}

fn db_err(e: sqlx::Error) -> String {
    format!("database error: {e}")
}

impl SyncStore {
    async fn add_price_report(&self, r: PriceReport) -> Result<(), String> {
        let oldest = Utc::now() - Duration::days(KEEP_DAYS);
        match self {
            Self::Postgres(pool) => {
                sqlx::query("DELETE FROM price_reports WHERE created_at < $1")
                    .bind(oldest)
                    .execute(pool)
                    .await
                    .map_err(db_err)?;
                let stored: i64 = sqlx::query("SELECT count(*) AS n FROM price_reports")
                    .fetch_one(pool)
                    .await
                    .map_err(db_err)?
                    .get("n");
                if stored >= MAX_STORED {
                    return Err(FULL.into());
                }
                sqlx::query(
                    "INSERT INTO price_reports (report_id, item_kind, catalog_id, name, reason, shown_cents, \
                     expected_cents, source, recorded_at, comment, app) \
                     VALUES ($1, $2, $3, $4, $5, $6, $7, $8, $9, $10, $11) ON CONFLICT (report_id) DO NOTHING",
                )
                .bind(r.id.to_string())
                .bind(&r.item_kind)
                .bind(&r.catalog_id)
                .bind(&r.name)
                .bind(r.reason.as_str())
                .bind(r.shown_cents)
                .bind(r.expected_cents)
                .bind(&r.source)
                .bind(&r.recorded_at)
                .bind(&r.comment)
                .bind(&r.app)
                .execute(pool)
                .await
                .map_err(db_err)?;
            }
            Self::Memory(mem) => {
                let mut reports = mem.price_reports.lock().map_err(|_| "lock poisoned")?;
                reports.retain(|_, stored| stored.created_at >= oldest);
                if reports.len() as i64 >= MAX_STORED {
                    return Err(FULL.into());
                }
                reports.entry(r.id).or_insert_with(|| StoredReport {
                    item_kind: r.item_kind,
                    catalog_id: r.catalog_id,
                    name: r.name,
                    reason: r.reason.as_str().into(),
                    shown_cents: r.shown_cents,
                    expected_cents: r.expected_cents,
                    source: r.source,
                    recorded_at: r.recorded_at,
                    comment: r.comment,
                    app: r.app,
                    created_at: Utc::now(),
                });
            }
        }
        Ok(())
    }

    /// Les signalements en attente, du plus récent au plus ancien.
    async fn price_reports(&self) -> Result<Vec<StoredReport>, String> {
        match self {
            Self::Postgres(pool) => {
                let rows = sqlx::query("SELECT * FROM price_reports ORDER BY created_at DESC")
                    .fetch_all(pool)
                    .await
                    .map_err(db_err)?;
                Ok(rows
                    .iter()
                    .map(|row| StoredReport {
                        item_kind: row.get("item_kind"),
                        catalog_id: row.get("catalog_id"),
                        name: row.get("name"),
                        reason: row.get("reason"),
                        shown_cents: row.get("shown_cents"),
                        expected_cents: row.get("expected_cents"),
                        source: row.get("source"),
                        recorded_at: row.get("recorded_at"),
                        comment: row.get("comment"),
                        app: row.get("app"),
                        created_at: row.get("created_at"),
                    })
                    .collect())
            }
            Self::Memory(mem) => {
                let reports = mem.price_reports.lock().map_err(|_| "lock poisoned")?;
                let mut all: Vec<StoredReport> = reports.values().cloned().collect();
                all.sort_by_key(|r| std::cmp::Reverse(r.created_at));
                Ok(all)
            }
        }
    }

    /// Efface les signalements traités d'une carte ou d'un produit.
    async fn close_price_reports(&self, catalog_id: &str) -> Result<(), String> {
        match self {
            Self::Postgres(pool) => {
                sqlx::query("DELETE FROM price_reports WHERE catalog_id = $1")
                    .bind(catalog_id)
                    .execute(pool)
                    .await
                    .map_err(db_err)?;
            }
            Self::Memory(mem) => {
                let mut reports = mem.price_reports.lock().map_err(|_| "lock poisoned")?;
                reports.retain(|_, r| r.catalog_id != catalog_id);
            }
        }
        Ok(())
    }
}

async fn receive(
    State(state): State<AppState>,
    headers: HeaderMap,
    Json(report): Json<PriceReport>,
) -> Result<Json<serde_json::Value>, ApiError> {
    // Sans base persistante, le signalement serait perdu : l'app le garde et réessaie.
    if !state.accounts_enabled {
        return Err((StatusCode::SERVICE_UNAVAILABLE, "price reports disabled (DATABASE_URL)".into()));
    }
    let report = report.checked().map_err(|e| (StatusCode::BAD_REQUEST, e.to_string()))?;
    let key = client_ip(&headers);
    let limiter = &state.auth_limits.reports_per_ip;
    if !limiter.allows(&key) {
        return Err(too_many_attempts());
    }
    limiter.record(&key);
    state.sync_store.add_price_report(report).await.map_err(|e| {
        tracing::error!("signalement de prix non enregistré : {e}");
        (StatusCode::SERVICE_UNAVAILABLE, "price report not stored".into())
    })?;
    Ok(Json(serde_json::json!({ "status": "ok" })))
}

// ---------------------------------------------------------------------------------------------
// Page d'administration
// ---------------------------------------------------------------------------------------------

#[derive(Deserialize)]
struct AdminForm {
    #[serde(default)]
    token: String,
    /// Carte ou produit dont les signalements sont traités.
    #[serde(default)]
    done: String,
}

fn login_form(status: StatusCode, error: Option<&str>) -> Response {
    let body = format!(
        r#"{}<form method="post" action="/admin/price-reports"><label for="token">Code d'administration</label><input id="token" name="token" type="password" autocomplete="current-password" required><button type="submit">Voir les signalements</button></form>"#,
        error_box(error)
    );
    page(status, "fr", "Prix signalés", &body)
}

async fn login_page() -> Response {
    login_form(StatusCode::OK, None)
}

async fn admin_page(State(state): State<AppState>, headers: HeaderMap, Form(form): Form<AdminForm>) -> Response {
    let Some(expected) = state.admin_token.as_deref() else {
        let text = "Page désactivée : la variable PRICEDEX_ADMIN_TOKEN n'est pas définie sur le serveur.";
        return login_form(StatusCode::SERVICE_UNAVAILABLE, Some(text));
    };
    let attempts = &state.auth_limits.failures_per_account;
    if check_ip_limit(&state, &headers).is_err() || !attempts.allows(ADMIN_KEY) {
        return login_form(StatusCode::TOO_MANY_REQUESTS, Some(throttled("fr")));
    }
    if !admin_token_matches(Some(form.token.trim()), expected) {
        attempts.record(ADMIN_KEY);
        return login_form(StatusCode::UNAUTHORIZED, Some("Code incorrect."));
    }
    let store = &state.sync_store;
    let closed = match form.done.as_str() {
        "" => Ok(()),
        done => store.close_price_reports(done).await,
    };
    match (closed, store.price_reports().await) {
        (Ok(()), Ok(reports)) => page(StatusCode::OK, "fr", "Prix signalés", &report_list(&reports, form.token.trim())),
        (Err(e), _) | (_, Err(e)) => {
            tracing::error!("signalements de prix illisibles : {e}");
            login_form(StatusCode::INTERNAL_SERVER_ERROR, Some("La base ne répond pas. Réessaie dans quelques minutes."))
        }
    }
}

/// Clé des essais ratés, à part des adresses e-mail des comptes.
const ADMIN_KEY: &str = "admin:price-reports";

fn euros(cents: i64) -> String {
    format!("{},{:02}\u{a0}€", cents / 100, cents % 100)
}

/// Un bloc par carte : les plus signalées d'abord, puis les plus récentes.
fn report_list(reports: &[StoredReport], token: &str) -> String {
    if reports.is_empty() {
        return "<p>Aucun signalement en attente.</p>".into();
    }
    let mut groups: Vec<Vec<&StoredReport>> = Vec::new();
    for report in reports {
        match groups.iter_mut().find(|g| g[0].catalog_id == report.catalog_id) {
            Some(group) => group.push(report),
            None => groups.push(vec![report]),
        }
    }
    groups.sort_by_key(|g| std::cmp::Reverse(g.len()));
    let mut html = format!("<p>Signalements en attente : {}. Articles concernés : {}.</p>", reports.len(), groups.len());
    for group in groups {
        let first = group[0];
        let reasons: BTreeSet<&str> = group.iter().map(|r| Reason::label(&r.reason)).collect();
        html.push_str(&format!(
            "<h2>{}</h2><p>{} ({}), {} signalement{} : {}</p><ul>",
            html_escape(if first.name.is_empty() { &first.catalog_id } else { &first.name }),
            html_escape(&first.catalog_id),
            if first.item_kind == "card" { "carte" } else { "scellé" },
            group.len(),
            if group.len() > 1 { "s" } else { "" },
            reasons.into_iter().collect::<Vec<_>>().join(", "),
        ));
        for r in group {
            let facts: Vec<String> = [
                Some(r.created_at.format("%d/%m/%Y").to_string()),
                r.shown_cents.map(|c| format!("affiché {}", euros(c))),
                r.expected_cents.map(|c| format!("attendu {}", euros(c))),
                r.source.clone(),
                r.recorded_at.as_deref().map(|d| format!("relevé {}", d.get(..10).unwrap_or(d))),
                Some(r.app.clone()).filter(|a| !a.is_empty()),
            ]
            .into_iter()
            .flatten()
            .collect();
            let comment = r.comment.as_deref().map(|c| format!("<br>« {} »", html_escape(c))).unwrap_or_default();
            html.push_str(&format!("<li>{}{comment}</li>", html_escape(&facts.join(", "))));
        }
        html.push_str(&format!(
            r#"</ul><form method="post" action="/admin/price-reports"><input type="hidden" name="token" value="{}"><input type="hidden" name="done" value="{}"><button class="quiet" type="submit">Traité, effacer</button></form>"#,
            html_escape(token),
            html_escape(&first.catalog_id),
        ));
    }
    html
}

#[cfg(test)]
mod tests {
    use axum::body::to_bytes;

    use super::*;
    use crate::tests::test_state;

    fn report(id: u128, catalog_id: &str, comment: &str) -> PriceReport {
        serde_json::from_value(serde_json::json!({
            "id": Uuid::from_u128(id), "item_kind": "card", "catalog_id": catalog_id, "name": "Pikachu <b>",
            "reason": "too_high", "shown_cents": 1250, "expected_cents": 400, "source": "cardmarket",
            "recorded_at": "2026-12-23T13:44:00Z", "comment": comment, "app": "Android 0.18.0",
        }))
        .unwrap()
    }

    async fn send(state: &AppState, report: PriceReport) -> StatusCode {
        match receive(State(state.clone()), HeaderMap::new(), Json(report)).await {
            Ok(_) => StatusCode::OK,
            Err((status, _)) => status,
        }
    }

    async fn read(state: &AppState, token: &str, done: &str) -> (StatusCode, String) {
        let form = Form(AdminForm { token: token.into(), done: done.into() });
        let response = admin_page(State(state.clone()), HeaderMap::new(), form).await;
        let status = response.status();
        (status, String::from_utf8(to_bytes(response.into_body(), 1 << 20).await.unwrap().to_vec()).unwrap())
    }

    /// Même parcours en mémoire et, si `TEST_DATABASE_URL` est défini, sur une vraie base.
    async fn round_trip(state: AppState) {
        assert_eq!(send(&state, report(1, "pkmn-sv02-203", "vendue 4 € hier\n<script>")).await, StatusCode::OK);
        // Renvoyé par l'app, qui n'avait pas reçu la réponse : compté une seule fois.
        assert_eq!(send(&state, report(1, "pkmn-sv02-203", "")).await, StatusCode::OK);
        assert_eq!(send(&state, report(2, "pkmn-sv02-203", "")).await, StatusCode::OK);
        assert_eq!(send(&state, report(3, "pkmn-A-!", "")).await, StatusCode::OK);

        assert_eq!(read(&state, "mauvais", "").await.0, StatusCode::UNAUTHORIZED);
        let (status, html) = read(&state, "bon", "").await;
        assert_eq!(status, StatusCode::OK);
        assert!(html.contains("en attente : 3. Articles concernés : 2."), "{html}");
        assert!(html.contains("affiché 12,50\u{a0}€") && html.contains("attendu 4,00\u{a0}€"));
        assert!(html.contains("vendue 4 € hier &lt;script&gt;") && !html.contains("<script>") && !html.contains("Pikachu <b>"));

        let (_, html) = read(&state, "bon", "pkmn-sv02-203").await;
        assert!(html.contains("en attente : 1.") && !html.contains("pkmn-sv02-203"));
    }

    #[tokio::test]
    async fn reports_are_kept_then_closed() {
        round_trip(test_state(Some("bon"))).await;
    }

    #[tokio::test]
    async fn reports_survive_in_postgres() {
        let Ok(url) = std::env::var("TEST_DATABASE_URL") else { return };
        let mut state = test_state(Some("bon"));
        state.sync_store = SyncStore::connect_postgres(&url).await.unwrap();
        round_trip(state).await;
    }

    #[tokio::test]
    async fn abuse_and_nonsense_are_refused() {
        let state = test_state(Some("bon"));
        assert_eq!(send(&state, report(1, "pas un identifiant", "")).await, StatusCode::BAD_REQUEST);
        let long = report(2, "pkmn-x-1", &"é".repeat(2_000)).checked().unwrap();
        assert_eq!(long.comment.unwrap().chars().count(), MAX_COMMENT_CHARS);
        let absurd = PriceReport { expected_cents: Some(i64::MAX), shown_cents: Some(-5), ..report(3, "pkmn-x-1", " ") };
        let absurd = absurd.checked().unwrap();
        assert_eq!((absurd.expected_cents, absurd.shown_cents, absurd.comment), (None, None, None));

        let mut last = StatusCode::OK;
        for n in 10..40 {
            last = send(&state, report(n, "pkmn-x-1", "")).await;
        }
        assert_eq!(last, StatusCode::TOO_MANY_REQUESTS);

        // Sans base persistante ni code d'administration : tout est fermé.
        let closed = AppState { accounts_enabled: false, ..test_state(None) };
        assert_eq!(send(&closed, report(1, "pkmn-x-1", "")).await, StatusCode::SERVICE_UNAVAILABLE);
        assert_eq!(read(&closed, "", "").await.0, StatusCode::SERVICE_UNAVAILABLE);
    }
}
