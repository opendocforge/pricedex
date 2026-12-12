use std::collections::HashMap;
use std::sync::{Arc, Mutex};

use pricedex_domain::CollectionEntry;
use serde::{Deserialize, Serialize};
use uuid::Uuid;

#[derive(Debug, Clone)]
pub struct UserRecord {
    pub user_id: String,
    pub email: String,
    pub password_hash: String,
    pub entries: Vec<CollectionEntry>,
}

/// Lightweight account & cloud LWW collection sync store for multi-device synchronization.
#[derive(Clone, Default)]
pub struct SyncStore {
    users_by_email: Arc<Mutex<HashMap<String, UserRecord>>>,
    tokens_to_email: Arc<Mutex<HashMap<String, String>>>,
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
    pub fn register(&self, email: &str, password: &str) -> Result<AuthResponse, &'static str> {
        let normalized = email.trim().to_ascii_lowercase();
        if !normalized.contains('@') || password.len() < 6 {
            return Err("invalid email or password (min 6 chars)");
        }
        let mut users = self.users_by_email.lock().map_err(|_| "lock poisoned")?;
        if users.contains_key(&normalized) {
            return Err("account already exists");
        }
        let user_id = Uuid::new_v4().to_string();
        let token = format!("pdx_{}", Uuid::new_v4().simple());
        users.insert(
            normalized.clone(),
            UserRecord {
                user_id: user_id.clone(),
                email: normalized.clone(),
                password_hash: simple_salted_hash(&normalized, password),
                entries: Vec::new(),
            },
        );
        self.tokens_to_email
            .lock()
            .map_err(|_| "lock poisoned")?
            .insert(token.clone(), normalized.clone());

        Ok(AuthResponse {
            user_id,
            email: normalized,
            bearer_token: token,
        })
    }

    pub fn login(&self, email: &str, password: &str) -> Result<AuthResponse, &'static str> {
        let normalized = email.trim().to_ascii_lowercase();
        let users = self.users_by_email.lock().map_err(|_| "lock poisoned")?;
        let user = users.get(&normalized).ok_or("invalid credentials")?;
        if user.password_hash != simple_salted_hash(&normalized, password) {
            return Err("invalid credentials");
        }
        let token = format!("pdx_{}", Uuid::new_v4().simple());
        self.tokens_to_email
            .lock()
            .map_err(|_| "lock poisoned")?
            .insert(token.clone(), normalized.clone());

        Ok(AuthResponse {
            user_id: user.user_id.clone(),
            email: user.email.clone(),
            bearer_token: token,
        })
    }

    pub fn sync_collection(
        &self,
        bearer_token: &str,
        incoming: Vec<CollectionEntry>,
    ) -> Result<SyncCollectionResult, &'static str> {
        let email = self
            .tokens_to_email
            .lock()
            .map_err(|_| "lock poisoned")?
            .get(bearer_token)
            .cloned()
            .ok_or("unauthorized")?;

        let mut users = self.users_by_email.lock().map_err(|_| "lock poisoned")?;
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

fn simple_salted_hash(salt: &str, secret: &str) -> String {
    // Deterministic FNV-1a 128-bit digest for lightweight dev/alpha auth; swap to Argon2 in prod.
    let mut h1: u64 = 0xcbf2_9ce4_8422_2325;
    let mut h2: u64 = 0x1000_0000_01b3_1337;
    for b in salt.bytes().chain(b":".iter().copied()).chain(secret.bytes()) {
        h1 ^= b as u64;
        h1 = h1.wrapping_mul(0x0100_0000_01b3);
        h2 ^= (b as u64).rotate_left(3);
        h2 = h2.wrapping_mul(0x9e37_79b9_7f4a_7c15);
    }
    format!("{h1:016x}{h2:016x}")
}
