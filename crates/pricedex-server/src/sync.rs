use std::collections::HashMap;
use std::sync::{Arc, Mutex};
use std::time::Duration;

use argon2::password_hash::{rand_core::OsRng, PasswordHash, PasswordHasher, PasswordVerifier, SaltString};
use argon2::Argon2;
use chrono::{DateTime, Utc};
use pricedex_domain::CollectionEntry;
use serde::{Deserialize, Serialize};
use sqlx::postgres::PgPoolOptions;
use sqlx::{PgPool, Row};
use uuid::Uuid;

#[derive(Debug, Clone)]
pub struct UserRecord {
    pub user_id: String,
    pub email: String,
    pub password_hash: String,
    pub entries: Vec<CollectionEntry>,
}

/// Stockage des comptes et de la collection LWW :
/// - `Postgres` (Neon / Supabase / RDS) si `DATABASE_URL` est défini → 100 % persistant.
/// - `Memory` en secours pour le dev local et les tests unitaires.
#[derive(Clone)]
pub enum SyncStore {
    Postgres(PgPool),
    Memory(MemorySyncStore),
}

#[derive(Clone, Default)]
pub struct MemorySyncStore {
    users_by_email: Arc<Mutex<HashMap<String, UserRecord>>>,
    tokens_to_email: Arc<Mutex<HashMap<String, String>>>,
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
}

#[derive(Debug, Serialize)]
pub struct AuthResponse {
    pub user_id: String,
    pub email: String,
    pub bearer_token: String,
}

#[derive(Debug, Deserialize, Serialize)]
pub struct SyncCollectionPayload {
    pub entries: Vec<CollectionEntry>,
}

#[derive(Debug, Serialize)]
pub struct SyncCollectionResult {
    pub merged_count: usize,
    pub total_cloud_entries: usize,
    pub entries: Vec<CollectionEntry>,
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

        Ok(())
    }

    pub async fn register(&self, email: &str, password: &str) -> Result<AuthResponse, String> {
        let normalized = email.trim().to_ascii_lowercase();
        if !normalized.contains('@') || password.len() < 6 {
            return Err("invalid email or password (min 6 chars)".into());
        }
        let password_hash = hash_password(password)?;
        let user_id = Uuid::new_v4().to_string();
        let token = format!("pdx_{}", Uuid::new_v4().simple());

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
                    .bind(&token)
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
                        entries: Vec::new(),
                    },
                );
                mem.tokens_to_email
                    .lock()
                    .map_err(|_| "lock poisoned")?
                    .insert(token.clone(), normalized.clone());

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
        let token = format!("pdx_{}", Uuid::new_v4().simple());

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
                    .bind(&token)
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
                    .insert(token.clone(), normalized.clone());

                Ok(AuthResponse {
                    user_id: user.user_id.clone(),
                    email: user.email.clone(),
                    bearer_token: token,
                })
            }
        }
    }

    pub async fn sync_collection(
        &self,
        bearer_token: &str,
        incoming: Vec<CollectionEntry>,
    ) -> Result<SyncCollectionResult, String> {
        match self {
            Self::Postgres(pool) => {
                let row = sqlx::query("SELECT user_id FROM auth_tokens WHERE token = $1")
                    .bind(bearer_token)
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
                for entry in incoming {
                    let payload = serde_json::to_value(&entry)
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
                    .bind(&entry.id)
                    .bind(entry.updated_at)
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
                    if let Ok(entry) = serde_json::from_value::<CollectionEntry>(val) {
                        entries.push(entry);
                    }
                }

                Ok(SyncCollectionResult {
                    merged_count,
                    total_cloud_entries: entries.len(),
                    entries,
                })
            }
            Self::Memory(mem) => {
                let email = mem
                    .tokens_to_email
                    .lock()
                    .map_err(|_| "lock poisoned")?
                    .get(bearer_token)
                    .cloned()
                    .ok_or("unauthorized")?;

                let mut users = mem.users_by_email.lock().map_err(|_| "lock poisoned")?;
                let user = users.get_mut(&email).ok_or("unauthorized")?;

                let mut by_id: HashMap<String, CollectionEntry> = user
                    .entries
                    .drain(..)
                    .map(|e| (e.id.clone(), e))
                    .collect();

                let mut merged_count = 0usize;
                for entry in incoming {
                    match by_id.get(&entry.id) {
                        Some(existing) if existing.updated_at >= entry.updated_at => {}
                        _ => {
                            by_id.insert(entry.id.clone(), entry);
                            merged_count += 1;
                        }
                    }
                }

                let mut merged_entries: Vec<CollectionEntry> = by_id.into_values().collect();
                merged_entries.sort_by_key(|e| std::cmp::Reverse(e.updated_at));
                user.entries = merged_entries.clone();

                Ok(SyncCollectionResult {
                    merged_count,
                    total_cloud_entries: merged_entries.len(),
                    entries: merged_entries,
                })
            }
        }
    }
}

fn hash_password(password: &str) -> Result<String, String> {
    let salt = SaltString::generate(&mut OsRng);
    Argon2::default()
        .hash_password(password.as_bytes(), &salt)
        .map(|h| h.to_string())
        .map_err(|e| format!("password hash error: {e}"))
}

fn verify_password(password: &str, encoded_hash: &str) -> bool {
    let Ok(parsed) = PasswordHash::new(encoded_hash) else {
        return false;
    };
    Argon2::default()
        .verify_password(password.as_bytes(), &parsed)
        .is_ok()
}
