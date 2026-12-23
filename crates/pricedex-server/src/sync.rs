use std::collections::HashMap;
use std::sync::{Arc, Mutex};
use std::time::Duration;

use argon2::password_hash::{rand_core::OsRng, PasswordHash, PasswordHasher, PasswordVerifier, SaltString};
use argon2::Argon2;
use chrono::{DateTime, Utc};
use pricedex_domain::SyncEntry;

use crate::accounts::{self, MailToken};
use crate::price_reports::{self, StoredReport};
use crate::auth::{new_token, token_digest, MAX_PASSWORD_LEN, MIN_PASSWORD_LEN, TOKEN_TTL_DAYS};
use serde::{Deserialize, Serialize};
use sqlx::postgres::PgPoolOptions;
use sqlx::{PgPool, Row};
use uuid::Uuid;

#[derive(Debug, Clone)]
pub struct UserRecord {
    pub user_id: String,
    pub email: String,
    pub password_hash: String,
    /// L'adresse a été confirmée (lien reçu par e-mail ou connexion Google).
    pub email_verified: bool,
    /// Entrées et pierres tombales (entrées supprimées), en Last-Write-Wins.
    pub entries: Vec<SyncEntry>,
}

/// Stockage des comptes et de la collection LWW :
/// - `Postgres` (Neon / Supabase / RDS) si `DATABASE_URL` est défini → 100 % persistant.
/// - `Memory` en secours pour le dev local et les tests unitaires.
#[derive(Clone)]
pub enum SyncStore {
    Postgres(PgPool),
    Memory(MemorySyncStore),
}

/// E-mail du compte et date d'émission d'un jeton gardé en mémoire.
type IssuedToken = (String, DateTime<Utc>);

#[derive(Clone, Default)]
pub struct MemorySyncStore {
    pub(crate) users_by_email: Arc<Mutex<HashMap<String, UserRecord>>>,
    /// Empreinte du jeton → (e-mail, date d'émission).
    pub(crate) tokens_to_email: Arc<Mutex<HashMap<String, IssuedToken>>>,
    /// Empreinte d'un jeton envoyé par e-mail → (usage, e-mail, date d'émission).
    pub(crate) mail_tokens: Arc<Mutex<HashMap<String, MailToken>>>,
    shares_by_id: Arc<Mutex<HashMap<String, PublicShareRecord>>>,
    pub(crate) price_reports: Arc<Mutex<HashMap<Uuid, StoredReport>>>,
}

impl Default for SyncStore {
    fn default() -> Self {
        Self::Memory(MemorySyncStore::default())
    }
}

#[derive(Debug, Deserialize)]
pub struct AuthRequest {
    pub email: String,
    pub password: String,
    /// Langue de l'app (`fr` ou `en`), pour l'e-mail de confirmation.
    #[serde(default)]
    pub lang: Option<String>,
}

#[derive(Debug, Deserialize)]
pub struct GoogleAuthRequest {
    pub id_token: String,
}

#[derive(Debug, Serialize)]
pub struct AuthResponse {
    pub user_id: String,
    pub email: String,
    pub bearer_token: String,
}

/// Export RGPD d'un compte (voir [`SyncStore::export_account`]).
#[derive(Debug, Clone, Serialize)]
pub struct AccountExport {
    pub exported_at: DateTime<Utc>,
    pub user_id: String,
    pub email: String,
    pub email_verified: bool,
    /// Inconnue pour le stockage en mémoire (développement local).
    pub created_at: Option<DateTime<Utc>>,
    pub open_sessions: u32,
    pub collection: Vec<SyncEntry>,
}

#[derive(Debug, Deserialize, Serialize)]
pub struct SyncCollectionPayload {
    /// Entrées et pierres tombales envoyées par l'appareil (ancien format accepté).
    pub entries: Vec<SyncEntry>,
}

#[derive(Debug, Serialize)]
pub struct SyncCollectionResult {
    pub merged_count: usize,
    /// Nombre d'entrées vivantes (hors pierres tombales).
    pub total_cloud_entries: usize,
    /// Entrées et pierres tombales : les appareils appliquent aussi les suppressions.
    pub entries: Vec<SyncEntry>,
}

#[derive(Debug, Clone, Deserialize, Serialize)]
pub struct PublicShareItem {
    pub name: String,
    pub number: String,
    #[serde(default)]
    pub language: String,
    #[serde(default)]
    pub condition: String,
    #[serde(default = "default_qty")]
    pub quantity: u32,
    #[serde(default)]
    pub price_cents: i64,
    #[serde(default)]
    pub image_url: Option<String>,
}

fn default_qty() -> u32 {
    1
}

#[derive(Debug, Clone, Deserialize, Serialize)]
pub struct PublicShareRequest {
    pub title: String,
    pub kind: String,
    #[serde(default)]
    pub owner_label: Option<String>,
    #[serde(default = "default_cur")]
    pub currency: String,
    pub total_cents: i64,
    pub items: Vec<PublicShareItem>,
}

fn default_cur() -> String {
    "EUR".into()
}

#[derive(Debug, Clone, Deserialize, Serialize)]
pub struct PublicShareRecord {
    pub share_id: String,
    pub title: String,
    pub kind: String,
    pub owner_label: String,
    pub currency: String,
    pub total_cents: i64,
    pub items: Vec<PublicShareItem>,
    pub created_at: DateTime<Utc>,
}

impl SyncStore {
    pub fn storage_kind(&self) -> &'static str {
        match self {
            Self::Postgres(_) => "postgres",
            Self::Memory(_) => "memory",
        }
    }

    /// Connecte un pool Postgres (Neon serverless compatible) et crée le schéma si absent.
    pub async fn connect_postgres(database_url: &str) -> Result<Self, sqlx::Error> {
        let pool = PgPoolOptions::new()
            .max_connections(5)
            .acquire_timeout(Duration::from_secs(20))
            .idle_timeout(Duration::from_secs(120))
            .test_before_acquire(true)
            .connect(database_url)
            .await?;

        Self::init_schema(&pool).await?;
        Ok(Self::Postgres(pool))
    }

    async fn init_schema(pool: &PgPool) -> Result<(), sqlx::Error> {
        sqlx::query(
            r#"
            CREATE TABLE IF NOT EXISTS users (
                id TEXT PRIMARY KEY,
                email TEXT UNIQUE NOT NULL,
                password_hash TEXT NOT NULL,
                created_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
            )
            "#,
        )
        .execute(pool)
        .await?;

        sqlx::query(
            r#"
            CREATE TABLE IF NOT EXISTS auth_tokens (
                token TEXT PRIMARY KEY,
                user_id TEXT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
                created_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
            )
            "#,
        )
        .execute(pool)
        .await?;

        // La colonne `token` ne contient plus que des empreintes SHA-256. Les jetons émis
        // avant ce changement étaient stockés en clair : on les remplace par leur empreinte,
        // ce qui garde les sessions ouvertes.
        sqlx::query(
            r#"
            UPDATE auth_tokens
            SET token = encode(sha256(convert_to(token, 'UTF8')), 'hex')
            WHERE token LIKE 'pdx\_%'
            "#,
        )
        .execute(pool)
        .await?;

        sqlx::query(
            r#"
            CREATE TABLE IF NOT EXISTS cloud_collection_entries (
                user_id TEXT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
                entry_id TEXT NOT NULL,
                updated_at TIMESTAMPTZ NOT NULL,
                payload JSONB NOT NULL,
                PRIMARY KEY (user_id, entry_id)
            )
            "#,
        )
        .execute(pool)
        .await?;

        sqlx::query(
            r#"
            CREATE INDEX IF NOT EXISTS idx_cloud_entries_user_updated
                ON cloud_collection_entries (user_id, updated_at DESC)
            "#,
        )
        .execute(pool)
        .await?;

        sqlx::query(
            r#"
            CREATE TABLE IF NOT EXISTS public_shares (
                share_id TEXT PRIMARY KEY,
                title TEXT NOT NULL,
                kind TEXT NOT NULL,
                owner_label TEXT NOT NULL,
                currency TEXT NOT NULL,
                total_cents BIGINT NOT NULL,
                payload JSONB NOT NULL,
                created_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
            )
            "#,
        )
        .execute(pool)
        .await?;

        price_reports::init_schema(pool).await?;
        accounts::init_schema(pool).await
    }

    pub async fn register(&self, email: &str, password: &str) -> Result<AuthResponse, String> {
        let normalized = email.trim().to_ascii_lowercase();
        if !normalized.contains('@') || normalized.len() > 254 {
            return Err(format!("invalid email or password (min {MIN_PASSWORD_LEN} chars)"));
        }
        valid_password(password)?;
        let password_hash = hash_password(password)?;
        let user_id = Uuid::new_v4().to_string();
        let token = new_token();

        match self {
            Self::Postgres(pool) => {
                let inserted = sqlx::query(
                    "INSERT INTO users (id, email, password_hash) VALUES ($1, $2, $3) ON CONFLICT (email) DO NOTHING",
                )
                .bind(&user_id)
                .bind(&normalized)
                .bind(&password_hash)
                .execute(pool)
                .await
                .map_err(|e| format!("database error: {e}"))?;

                if inserted.rows_affected() == 0 {
                    return Err("account already exists".into());
                }

                sqlx::query("INSERT INTO auth_tokens (token, user_id) VALUES ($1, $2)")
                    .bind(token_digest(&token))
                    .bind(&user_id)
                    .execute(pool)
                    .await
                    .map_err(|e| format!("database error: {e}"))?;

                Ok(AuthResponse {
                    user_id,
                    email: normalized,
                    bearer_token: token,
                })
            }
            Self::Memory(mem) => {
                let mut users = mem.users_by_email.lock().map_err(|_| "lock poisoned")?;
                if users.contains_key(&normalized) {
                    return Err("account already exists".into());
                }
                users.insert(
                    normalized.clone(),
                    UserRecord {
                        user_id: user_id.clone(),
                        email: normalized.clone(),
                        password_hash,
                        email_verified: false,
                        entries: Vec::new(),
                    },
                );
                mem.tokens_to_email
                    .lock()
                    .map_err(|_| "lock poisoned")?
                    .insert(token_digest(&token), (normalized.clone(), Utc::now()));

                Ok(AuthResponse {
                    user_id,
                    email: normalized,
                    bearer_token: token,
                })
            }
        }
    }

    pub async fn login(&self, email: &str, password: &str) -> Result<AuthResponse, String> {
        let normalized = email.trim().to_ascii_lowercase();
        let token = new_token();
        self.purge_expired_tokens().await?;

        match self {
            Self::Postgres(pool) => {
                let row = sqlx::query("SELECT id, email, password_hash FROM users WHERE email = $1")
                    .bind(&normalized)
                    .fetch_optional(pool)
                    .await
                    .map_err(|e| format!("database error: {e}"))?
                    .ok_or_else(|| "invalid credentials".to_string())?;

                let user_id: String = row.get("id");
                let stored_email: String = row.get("email");
                let stored_hash: String = row.get("password_hash");

                if !verify_password(password, &stored_hash) {
                    return Err("invalid credentials".into());
                }

                sqlx::query("INSERT INTO auth_tokens (token, user_id) VALUES ($1, $2)")
                    .bind(token_digest(&token))
                    .bind(&user_id)
                    .execute(pool)
                    .await
                    .map_err(|e| format!("database error: {e}"))?;

                Ok(AuthResponse {
                    user_id,
                    email: stored_email,
                    bearer_token: token,
                })
            }
            Self::Memory(mem) => {
                let users = mem.users_by_email.lock().map_err(|_| "lock poisoned")?;
                let user = users.get(&normalized).ok_or("invalid credentials")?;
                if !verify_password(password, &user.password_hash) {
                    return Err("invalid credentials".into());
                }
                mem.tokens_to_email
                    .lock()
                    .map_err(|_| "lock poisoned")?
                    .insert(token_digest(&token), (normalized.clone(), Utc::now()));

                Ok(AuthResponse {
                    user_id: user.user_id.clone(),
                    email: user.email.clone(),
                    bearer_token: token,
                })
            }
        }
    }

    /// Révoque un jeton (déconnexion). Sans effet si le jeton est inconnu ou expiré.
    pub async fn revoke_token(&self, bearer_token: &str) -> Result<(), String> {
        let digest = token_digest(bearer_token);
        match self {
            Self::Postgres(pool) => {
                sqlx::query("DELETE FROM auth_tokens WHERE token = $1")
                    .bind(digest)
                    .execute(pool)
                    .await
                    .map_err(|e| format!("database error: {e}"))?;
            }
            Self::Memory(mem) => {
                mem.tokens_to_email
                    .lock()
                    .map_err(|_| "lock poisoned")?
                    .remove(&digest);
            }
        }
        Ok(())
    }

    /// Supprime le compte lié au jeton, avec sa collection et toutes ses sessions.
    /// Les partages publics, anonymes, ne sont pas rattachés au compte.
    pub async fn delete_account(&self, bearer_token: &str) -> Result<(), String> {
        let digest = token_digest(bearer_token);
        match self {
            Self::Postgres(pool) => {
                // Les jetons et les entrées de collection suivent par ON DELETE CASCADE.
                let deleted = sqlx::query(
                    "DELETE FROM users WHERE id = (\
                         SELECT user_id FROM auth_tokens \
                         WHERE token = $1 AND created_at > NOW() - make_interval(days => $2))",
                )
                .bind(digest)
                .bind(TOKEN_TTL_DAYS as i32)
                .execute(pool)
                .await
                .map_err(|e| format!("database error: {e}"))?;
                if deleted.rows_affected() == 0 {
                    return Err("unauthorized".into());
                }
            }
            Self::Memory(mem) => {
                let mut tokens = mem.tokens_to_email.lock().map_err(|_| "lock poisoned")?;
                let (email, issued_at) = tokens.get(&digest).cloned().ok_or("unauthorized")?;
                if Utc::now() - issued_at > chrono::Duration::days(TOKEN_TTL_DAYS) {
                    return Err("unauthorized".into());
                }
                tokens.retain(|_, (owner, _)| *owner != email);
                mem.users_by_email
                    .lock()
                    .map_err(|_| "lock poisoned")?
                    .remove(&email);
            }
        }
        Ok(())
    }

    /// Toutes les données du compte, pour le droit d'accès et à la portabilité (RGPD, art. 15
    /// et 20) : identifiant, e-mail, date de création, sessions ouvertes et collection
    /// sauvegardée (entrées supprimées comprises, marquées `deleted`). Jamais le mot de passe,
    /// même haché, ni les jetons.
    pub async fn export_account(&self, bearer_token: &str) -> Result<AccountExport, String> {
        let digest = token_digest(bearer_token);
        match self {
            Self::Postgres(pool) => {
                let row = sqlx::query(
                    "SELECT u.id, u.email, u.email_verified, u.created_at FROM users u \
                     JOIN auth_tokens t ON t.user_id = u.id \
                     WHERE t.token = $1 AND t.created_at > NOW() - make_interval(days => $2)",
                )
                .bind(&digest)
                .bind(TOKEN_TTL_DAYS as i32)
                .fetch_optional(pool)
                .await
                .map_err(|e| format!("database error: {e}"))?
                .ok_or_else(|| "unauthorized".to_string())?;
                let user_id: String = row.get("id");
                let email: String = row.get("email");
                let email_verified: bool = row.get("email_verified");
                let created_at: DateTime<Utc> = row.get("created_at");

                let open_sessions: i64 =
                    sqlx::query("SELECT COUNT(*) AS n FROM auth_tokens WHERE user_id = $1")
                        .bind(&user_id)
                        .fetch_one(pool)
                        .await
                        .map_err(|e| format!("database error: {e}"))?
                        .get("n");

                let rows = sqlx::query(
                    "SELECT payload FROM cloud_collection_entries \
                     WHERE user_id = $1 ORDER BY updated_at DESC",
                )
                .bind(&user_id)
                .fetch_all(pool)
                .await
                .map_err(|e| format!("database error: {e}"))?;
                let mut entries = Vec::with_capacity(rows.len());
                for r in rows {
                    let payload: serde_json::Value = r.get("payload");
                    entries.push(
                        serde_json::from_value(payload)
                            .map_err(|e| format!("serialization error: {e}"))?,
                    );
                }
                Ok(AccountExport {
                    exported_at: Utc::now(),
                    user_id,
                    email,
                    email_verified,
                    created_at: Some(created_at),
                    open_sessions: open_sessions.max(0) as u32,
                    collection: entries,
                })
            }
            Self::Memory(mem) => {
                let tokens = mem.tokens_to_email.lock().map_err(|_| "lock poisoned")?;
                let (email, issued_at) = tokens.get(&digest).cloned().ok_or("unauthorized")?;
                if Utc::now() - issued_at > chrono::Duration::days(TOKEN_TTL_DAYS) {
                    return Err("unauthorized".into());
                }
                let open_sessions = tokens.values().filter(|(owner, _)| *owner == email).count();
                drop(tokens);
                let users = mem.users_by_email.lock().map_err(|_| "lock poisoned")?;
                let user = users.get(&email).ok_or("unauthorized")?;
                let mut collection = user.entries.clone();
                collection.sort_by_key(|e| std::cmp::Reverse(e.entry.updated_at));
                Ok(AccountExport {
                    exported_at: Utc::now(),
                    user_id: user.user_id.clone(),
                    email: user.email.clone(),
                    email_verified: user.email_verified,
                    created_at: None,
                    open_sessions: open_sessions as u32,
                    collection,
                })
            }
        }
    }

    /// Supprime les jetons expirés (appelé à chaque connexion).
    async fn purge_expired_tokens(&self) -> Result<(), String> {
        match self {
            Self::Postgres(pool) => {
                sqlx::query(
                    "DELETE FROM auth_tokens WHERE created_at <= NOW() - make_interval(days => $1)",
                )
                .bind(TOKEN_TTL_DAYS as i32)
                .execute(pool)
                .await
                .map_err(|e| format!("database error: {e}"))?;
            }
            Self::Memory(mem) => {
                let cutoff = Utc::now() - chrono::Duration::days(TOKEN_TTL_DAYS);
                mem.tokens_to_email
                    .lock()
                    .map_err(|_| "lock poisoned")?
                    .retain(|_, (_, issued_at)| *issued_at > cutoff);
            }
        }
        Ok(())
    }

    pub async fn sync_collection(
        &self,
        bearer_token: &str,
        incoming: Vec<SyncEntry>,
    ) -> Result<SyncCollectionResult, String> {
        match self {
            Self::Postgres(pool) => {
                let row = sqlx::query(
                    "SELECT user_id FROM auth_tokens \
                     WHERE token = $1 AND created_at > NOW() - make_interval(days => $2)",
                )
                .bind(token_digest(bearer_token))
                .bind(TOKEN_TTL_DAYS as i32)
                .fetch_optional(pool)
                .await
                .map_err(|e| format!("database error: {e}"))?
                .ok_or_else(|| "unauthorized".to_string())?;
                let user_id: String = row.get("user_id");

                let mut tx = pool
                    .begin()
                    .await
                    .map_err(|e| format!("database error: {e}"))?;

                let mut merged_count = 0usize;
                for item in incoming {
                    let payload = serde_json::to_value(&item)
                        .map_err(|e| format!("serialization error: {e}"))?;
                    let res = sqlx::query(
                        r#"
                        INSERT INTO cloud_collection_entries (user_id, entry_id, updated_at, payload)
                        VALUES ($1, $2, $3, $4)
                        ON CONFLICT (user_id, entry_id) DO UPDATE
                        SET updated_at = EXCLUDED.updated_at,
                            payload = EXCLUDED.payload
                        WHERE EXCLUDED.updated_at > cloud_collection_entries.updated_at
                        "#,
                    )
                    .bind(&user_id)
                    .bind(&item.entry.id)
                    .bind(item.entry.updated_at)
                    .bind(payload)
                    .execute(&mut *tx)
                    .await
                    .map_err(|e| format!("database error: {e}"))?;
                    if res.rows_affected() > 0 {
                        merged_count += 1;
                    }
                }

                let rows = sqlx::query(
                    r#"
                    SELECT payload, updated_at
                    FROM cloud_collection_entries
                    WHERE user_id = $1
                    ORDER BY updated_at DESC
                    "#,
                )
                .bind(&user_id)
                .fetch_all(&mut *tx)
                .await
                .map_err(|e| format!("database error: {e}"))?;

                tx.commit()
                    .await
                    .map_err(|e| format!("database error: {e}"))?;

                let mut entries = Vec::with_capacity(rows.len());
                for r in rows {
                    let val: serde_json::Value = r.get("payload");
                    let _updated: DateTime<Utc> = r.get("updated_at");
                    if let Ok(entry) = serde_json::from_value::<SyncEntry>(val) {
                        entries.push(entry);
                    }
                }

                Ok(SyncCollectionResult {
                    merged_count,
                    total_cloud_entries: entries.iter().filter(|e| !e.deleted).count(),
                    entries,
                })
            }
            Self::Memory(mem) => {
                let (email, issued_at) = mem
                    .tokens_to_email
                    .lock()
                    .map_err(|_| "lock poisoned")?
                    .get(&token_digest(bearer_token))
                    .cloned()
                    .ok_or("unauthorized")?;
                if Utc::now() - issued_at > chrono::Duration::days(TOKEN_TTL_DAYS) {
                    return Err("unauthorized".into());
                }

                let mut users = mem.users_by_email.lock().map_err(|_| "lock poisoned")?;
                let user = users.get_mut(&email).ok_or("unauthorized")?;

                let mut by_id: HashMap<String, SyncEntry> = user
                    .entries
                    .drain(..)
                    .map(|e| (e.entry.id.clone(), e))
                    .collect();

                let mut merged_count = 0usize;
                for item in incoming {
                    match by_id.get(&item.entry.id) {
                        Some(existing) if existing.entry.updated_at >= item.entry.updated_at => {}
                        _ => {
                            by_id.insert(item.entry.id.clone(), item);
                            merged_count += 1;
                        }
                    }
                }

                let mut merged_entries: Vec<SyncEntry> = by_id.into_values().collect();
                merged_entries.sort_by_key(|e| std::cmp::Reverse(e.entry.updated_at));
                user.entries = merged_entries.clone();

                Ok(SyncCollectionResult {
                    merged_count,
                    total_cloud_entries: merged_entries.iter().filter(|e| !e.deleted).count(),
                    entries: merged_entries,
                })
            }
        }
    }

    /// Connexion ou création de compte via email vérifié Google OAuth (tokeninfo).
    pub async fn login_with_google_email(&self, email: &str) -> Result<AuthResponse, String> {
        let normalized = email.trim().to_ascii_lowercase();
        if !normalized.contains('@') {
            return Err("invalid google email".into());
        }
        let token = new_token();
        let random_hash = hash_password(&Uuid::new_v4().to_string())?;

        match self {
            Self::Postgres(pool) => {
                let existing = sqlx::query("SELECT id, email_verified FROM users WHERE email = $1")
                    .bind(&normalized)
                    .fetch_optional(pool)
                    .await
                    .map_err(|e| format!("database error: {e}"))?;
                let user_id = match existing {
                    Some(row) => {
                        let id = row.get::<String, _>("id");
                        // Compte créé avec cette adresse sans l'avoir confirmée : peut-être par
                        // quelqu'un d'autre. Google prouve qui en est le propriétaire, l'ancien
                        // mot de passe et ses sessions ne valent plus rien.
                        if !row.get::<bool, _>("email_verified") {
                            self.replace_password(&id, random_hash.clone()).await?;
                        }
                        id
                    }
                    None => {
                        let new_id = Uuid::new_v4().to_string();
                        sqlx::query(
                            "INSERT INTO users (id, email, password_hash, email_verified) \
                             VALUES ($1, $2, $3, TRUE) ON CONFLICT (email) DO NOTHING",
                        )
                        .bind(&new_id)
                        .bind(&normalized)
                        .bind(&random_hash)
                        .execute(pool)
                        .await
                        .map_err(|e| format!("database error: {e}"))?;
                        new_id
                    }
                };
                sqlx::query("INSERT INTO auth_tokens (token, user_id) VALUES ($1, $2)")
                    .bind(token_digest(&token))
                    .bind(&user_id)
                    .execute(pool)
                    .await
                    .map_err(|e| format!("database error: {e}"))?;
                Ok(AuthResponse {
                    user_id,
                    email: normalized,
                    bearer_token: token,
                })
            }
            Self::Memory(mem) => {
                let unverified = mem
                    .users_by_email
                    .lock()
                    .map_err(|_| "lock poisoned")?
                    .get(&normalized)
                    .is_some_and(|u| !u.email_verified);
                if unverified {
                    self.replace_password(&normalized, random_hash.clone()).await?;
                }
                let mut users = mem.users_by_email.lock().map_err(|_| "lock poisoned")?;
                let user_id = if let Some(u) = users.get(&normalized) {
                    u.user_id.clone()
                } else {
                    let id = Uuid::new_v4().to_string();
                    users.insert(
                        normalized.clone(),
                        UserRecord {
                            user_id: id.clone(),
                            email: normalized.clone(),
                            password_hash: random_hash,
                            email_verified: true,
                            entries: Vec::new(),
                        },
                    );
                    id
                };
                mem.tokens_to_email
                    .lock()
                    .map_err(|_| "lock poisoned")?
                    .insert(token_digest(&token), (normalized.clone(), Utc::now()));
                Ok(AuthResponse {
                    user_id,
                    email: normalized,
                    bearer_token: token,
                })
            }
        }
    }

    pub async fn create_public_share(
        &self,
        req: PublicShareRequest,
    ) -> Result<PublicShareRecord, String> {
        let share_id = Uuid::new_v4().simple().to_string()[..10].to_string();
        let owner_label = req
            .owner_label
            .filter(|s| !s.trim().is_empty())
            .unwrap_or_else(|| "Collectionneur PriceDex".into());
        let record = PublicShareRecord {
            share_id: share_id.clone(),
            title: req.title.chars().take(120).collect(),
            kind: req.kind.chars().take(32).collect(),
            owner_label: owner_label.chars().take(80).collect(),
            currency: req.currency.chars().take(8).collect(),
            total_cents: req.total_cents,
            items: req.items.into_iter().take(250).collect(),
            created_at: Utc::now(),
        };

        match self {
            Self::Postgres(pool) => {
                let payload = serde_json::to_value(&record.items)
                    .map_err(|e| format!("serialization error: {e}"))?;
                sqlx::query(
                    r#"
                    INSERT INTO public_shares (
                        share_id, title, kind, owner_label, currency, total_cents, payload, created_at
                    )
                    VALUES ($1, $2, $3, $4, $5, $6, $7, $8)
                    "#,
                )
                .bind(&record.share_id)
                .bind(&record.title)
                .bind(&record.kind)
                .bind(&record.owner_label)
                .bind(&record.currency)
                .bind(record.total_cents)
                .bind(payload)
                .bind(record.created_at)
                .execute(pool)
                .await
                .map_err(|e| format!("database error: {e}"))?;
                Ok(record)
            }
            Self::Memory(mem) => {
                mem.shares_by_id
                    .lock()
                    .map_err(|_| "lock poisoned")?
                    .insert(share_id, record.clone());
                Ok(record)
            }
        }
    }

    pub async fn get_public_share(
        &self,
        share_id: &str,
    ) -> Result<Option<PublicShareRecord>, String> {
        match self {
            Self::Postgres(pool) => {
                let row = sqlx::query(
                    r#"
                    SELECT share_id, title, kind, owner_label, currency, total_cents, payload, created_at
                    FROM public_shares
                    WHERE share_id = $1
                    "#,
                )
                .bind(share_id)
                .fetch_optional(pool)
                .await
                .map_err(|e| format!("database error: {e}"))?;
                let Some(r) = row else { return Ok(None) };
                let payload: serde_json::Value = r.get("payload");
                let items: Vec<PublicShareItem> =
                    serde_json::from_value(payload).unwrap_or_default();
                Ok(Some(PublicShareRecord {
                    share_id: r.get("share_id"),
                    title: r.get("title"),
                    kind: r.get("kind"),
                    owner_label: r.get("owner_label"),
                    currency: r.get("currency"),
                    total_cents: r.get("total_cents"),
                    items,
                    created_at: r.get("created_at"),
                }))
            }
            Self::Memory(mem) => Ok(mem
                .shares_by_id
                .lock()
                .map_err(|_| "lock poisoned")?
                .get(share_id)
                .cloned()),
        }
    }
}

/// Longueur du mot de passe : assez long pour résister, borné pour ne pas faire hacher un roman.
pub(crate) fn valid_password(password: &str) -> Result<(), String> {
    let len = password.chars().count();
    if (MIN_PASSWORD_LEN..=MAX_PASSWORD_LEN).contains(&len) {
        Ok(())
    } else {
        Err(format!("invalid email or password (min {MIN_PASSWORD_LEN} chars)"))
    }
}

pub(crate) fn hash_password(password: &str) -> Result<String, String> {
    let salt = SaltString::generate(&mut OsRng);
    Argon2::default()
        .hash_password(password.as_bytes(), &salt)
        .map(|h| h.to_string())
        .map_err(|e| format!("password hash error: {e}"))
}

pub(crate) fn verify_password(password: &str, encoded_hash: &str) -> bool {
    let Ok(parsed) = PasswordHash::new(encoded_hash) else {
        return false;
    };
    Argon2::default()
        .verify_password(password.as_bytes(), &parsed)
        .is_ok()
}

#[cfg(test)]
mod tests {
    use super::*;
    use chrono::{Duration, Utc};
    use pricedex_domain::{
        CardCondition, CardFinish, CardLanguage, CollectionEntry, Currency, ItemKind,
    };

    fn item(id: &str, updated_at: chrono::DateTime<Utc>, deleted: bool) -> SyncEntry {
        SyncEntry {
            entry: CollectionEntry {
                id: id.into(),
                binder_id: None,
                item_kind: ItemKind::Card,
                catalog_id: "pkmn-sv3pt5-199".into(),
                language: CardLanguage::Fr,
                finish: CardFinish::AltArt,
                condition: CardCondition::NM,
                graded: None,
                quantity: 1,
                purchase_price_cents: None,
                purchase_currency: Currency::Eur,
                acquired_at: None,
                notes: None,
                created_at: updated_at,
                updated_at,
            },
            deleted,
        }
    }

    #[tokio::test]
    async fn tombstones_replace_older_entries_and_are_not_counted() {
        let store = SyncStore::default();
        let token = store
            .register("collector@example.com", "un-mot-de-passe-solide")
            .await
            .unwrap()
            .bearer_token;
        let added = Utc::now() - Duration::hours(2);

        let first = store
            .sync_collection(
                &token,
                vec![item("e1", added, false), item("e2", added, false)],
            )
            .await
            .unwrap();
        assert_eq!(first.total_cloud_entries, 2);

        // Un appareil a supprimé e1 : sa pierre tombale remplace l'entrée dans le cloud.
        let deleted_at = added + Duration::hours(1);
        let second = store
            .sync_collection(&token, vec![item("e1", deleted_at, true)])
            .await
            .unwrap();
        assert_eq!(second.total_cloud_entries, 1);
        assert!(second
            .entries
            .iter()
            .any(|e| e.entry.id == "e1" && e.deleted));

        // Un autre appareil renvoie sa vieille copie de e1 : elle ne le ressuscite pas.
        let third = store
            .sync_collection(&token, vec![item("e1", added, false)])
            .await
            .unwrap();
        assert_eq!(third.merged_count, 0);
        assert_eq!(third.total_cloud_entries, 1);
    }

    #[tokio::test]
    async fn expired_tokens_are_refused_and_tokens_are_not_stored_in_clear() {
        let store = SyncStore::default();
        let token = store
            .register("ondine@example.com", "staross-staross")
            .await
            .unwrap()
            .bearer_token;
        let SyncStore::Memory(mem) = &store else {
            unreachable!()
        };
        {
            let tokens = mem.tokens_to_email.lock().unwrap();
            assert!(!tokens.contains_key(&token));
            assert!(tokens.contains_key(&token_digest(&token)));
        }
        store.sync_collection(&token, vec![]).await.unwrap();

        // Jeton émis il y a plus de TOKEN_TTL_DAYS jours : refusé.
        mem.tokens_to_email
            .lock()
            .unwrap()
            .get_mut(&token_digest(&token))
            .unwrap()
            .1 = Utc::now() - Duration::days(TOKEN_TTL_DAYS + 1);
        assert_eq!(
            store.sync_collection(&token, vec![]).await.unwrap_err(),
            "unauthorized"
        );
    }

    #[tokio::test]
    async fn exporting_an_account_returns_its_data_but_no_secret() {
        let store = SyncStore::default();
        let email = "ondine@example.com";
        let phone = store.register(email, "stari-stari-stari").await.unwrap();
        let _tablet = store.login(email, "stari-stari-stari").await.unwrap();
        store
            .sync_collection(
                &phone.bearer_token,
                vec![item("e1", Utc::now(), false), item("e2", Utc::now(), true)],
            )
            .await
            .unwrap();

        let export = store.export_account(&phone.bearer_token).await.unwrap();
        assert_eq!(export.email, email);
        assert_eq!(export.user_id, phone.user_id);
        assert_eq!(export.open_sessions, 2);
        assert_eq!(export.collection.len(), 2);
        let json = serde_json::to_string(&export).unwrap();
        assert!(!json.contains(&phone.bearer_token));
        assert!(!json.contains("argon2"));

        assert_eq!(
            store.export_account("pdx_inconnu").await.unwrap_err(),
            "unauthorized"
        );
    }

    #[tokio::test]
    async fn deleting_an_account_removes_its_data_and_every_session() {
        let store = SyncStore::default();
        let email = "pierre@example.com";
        let phone = store.register(email, "onix-onix-onix").await.unwrap();
        let tablet = store.login(email, "onix-onix-onix").await.unwrap();
        store
            .sync_collection(&phone.bearer_token, vec![item("e1", Utc::now(), false)])
            .await
            .unwrap();

        store.delete_account(&phone.bearer_token).await.unwrap();

        // Toutes les sessions sont fermées, y compris celle de l'autre appareil.
        for token in [&phone.bearer_token, &tablet.bearer_token] {
            assert_eq!(
                store.sync_collection(token, vec![]).await.unwrap_err(),
                "unauthorized"
            );
        }
        assert!(store.login(email, "onix-onix-onix").await.is_err());
        assert_eq!(
            store.delete_account(&phone.bearer_token).await.unwrap_err(),
            "unauthorized"
        );

        // L'adresse peut servir à un nouveau compte, qui repart d'une collection vide.
        let fresh = store.register(email, "onix-onix-onix").await.unwrap();
        let synced = store
            .sync_collection(&fresh.bearer_token, vec![])
            .await
            .unwrap();
        assert_eq!(synced.total_cloud_entries, 0);
    }
}
