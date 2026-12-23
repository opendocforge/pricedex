//! Jetons de session, limitation des tentatives de connexion et origines CORS.

use std::collections::HashMap;
use std::sync::Mutex;
use std::time::{Duration, Instant};

use axum::http::{header, HeaderMap, HeaderValue, Method};
use sha2::{Digest, Sha256};
use tower_http::cors::{AllowOrigin, CorsLayer};
use uuid::Uuid;

/// Durée de vie d'un jeton de session : au-delà, l'app demande une nouvelle connexion.
pub const TOKEN_TTL_DAYS: i64 = 90;

/// Longueur minimale d'un mot de passe (recommandation NIST SP 800-63B).
pub const MIN_PASSWORD_LEN: usize = 8;
pub const MAX_PASSWORD_LEN: usize = 256;

/// Nouveau jeton de session (244 bits aléatoires). Seule son empreinte est stockée.
pub fn new_token() -> String {
    format!("pdx_{}{}", Uuid::new_v4().simple(), Uuid::new_v4().simple())
}

/// Empreinte SHA-256 (hexadécimal) d'un jeton : c'est elle, et jamais le jeton, qui est
/// gardée en base. Une fuite de la base ne donne donc pas accès aux comptes.
pub fn token_digest(token: &str) -> String {
    let digest = Sha256::digest(token.as_bytes());
    digest.iter().map(|b| format!("{b:02x}")).collect()
}

/// Jeton `Bearer` de l'en-tête `Authorization`, s'il est présent et non vide.
pub fn bearer_token(headers: &HeaderMap) -> Option<&str> {
    headers
        .get(header::AUTHORIZATION)
        .and_then(|v| v.to_str().ok())
        .and_then(|s| s.strip_prefix("Bearer "))
        .map(str::trim)
        .filter(|t| !t.is_empty())
}

/// Nombre de proxys de confiance devant le serveur, chacun ajoutant à droite de
/// `X-Forwarded-For` l'adresse qui s'est connectée à lui (Render : 1). Variable
/// `TRUSTED_PROXY_HOPS`.
pub fn trusted_proxy_hops() -> usize {
    std::env::var("TRUSTED_PROXY_HOPS")
        .ok()
        .and_then(|v| v.trim().parse().ok())
        .unwrap_or(1)
}

/// Adresse du client, lue dans `X-Forwarded-For` en partant de la droite.
///
/// Les maillons de gauche viennent de l'appelant, qui peut écrire n'importe quoi : prendre le
/// premier permettrait de contourner la limite d'essais par adresse en changeant d'en-tête à
/// chaque requête. Seuls les maillons ajoutés par nos `hops` proxys sont fiables : on prend le
/// `hops`-ième en partant de la droite (le plus à gauche disponible si la liste est plus courte).
pub fn client_ip_with_hops(headers: &HeaderMap, hops: usize) -> String {
    let chain: Vec<&str> = headers
        .get_all("x-forwarded-for")
        .iter()
        .filter_map(|v| v.to_str().ok())
        .flat_map(|s| s.split(','))
        .map(str::trim)
        .filter(|s| !s.is_empty())
        .collect();
    if chain.is_empty() || hops == 0 {
        return "unknown".into();
    }
    let idx = chain.len().saturating_sub(hops);
    chain[idx].to_string()
}

pub fn client_ip(headers: &HeaderMap) -> String {
    client_ip_with_hops(headers, trusted_proxy_hops())
}

/// Compteur à fenêtre fixe : au plus `max` évènements par clé et par fenêtre.
pub struct RateLimiter {
    max: u32,
    window: Duration,
    hits: Mutex<HashMap<String, (Instant, u32)>>,
}

impl RateLimiter {
    pub fn new(max: u32, window: Duration) -> Self {
        Self {
            max,
            window,
            hits: Mutex::new(HashMap::new()),
        }
    }

    /// `true` tant que la clé n'a pas atteint la limite dans la fenêtre en cours.
    pub fn allows(&self, key: &str) -> bool {
        let now = Instant::now();
        let hits = self.hits.lock().unwrap_or_else(|e| e.into_inner());
        match hits.get(key) {
            Some((start, count)) if now.duration_since(*start) < self.window => *count < self.max,
            _ => true,
        }
    }

    /// Compte un évènement pour la clé.
    pub fn record(&self, key: &str) {
        let now = Instant::now();
        let mut hits = self.hits.lock().unwrap_or_else(|e| e.into_inner());
        // Les fenêtres expirées sont oubliées aussitôt : une adresse n'est pas gardée plus longtemps.
        hits.retain(|_, (start, _)| now.duration_since(*start) < self.window);
        let slot = hits.entry(key.to_string()).or_insert((now, 0));
        if now.duration_since(slot.0) >= self.window {
            *slot = (now, 0);
        }
        slot.1 += 1;
    }

    /// Efface le compteur d'une clé (après une connexion réussie).
    pub fn reset(&self, key: &str) {
        let mut hits = self.hits.lock().unwrap_or_else(|e| e.into_inner());
        hits.remove(key);
    }
}

/// Limites appliquées aux routes de connexion et d'inscription.
pub struct AuthLimits {
    /// Échecs de mot de passe par compte : 10 par quart d'heure.
    pub failures_per_account: RateLimiter,
    /// Tentatives (réussies ou non) par adresse : 60 par quart d'heure.
    pub attempts_per_ip: RateLimiter,
    /// E-mails envoyés à une même adresse : 3 par heure.
    pub mails_per_account: RateLimiter,
    /// Signalements de prix par adresse : 20 par heure.
    pub reports_per_ip: RateLimiter,
}

impl Default for AuthLimits {
    fn default() -> Self {
        let window = Duration::from_secs(15 * 60);
        Self {
            failures_per_account: RateLimiter::new(10, window),
            attempts_per_ip: RateLimiter::new(60, window),
            mails_per_account: RateLimiter::new(3, Duration::from_secs(60 * 60)),
            reports_per_ip: RateLimiter::new(20, Duration::from_secs(60 * 60)),
        }
    }
}

/// Origines web autorisées par `PRICEDEX_CORS_ORIGINS` (séparées par des virgules).
/// Les apps mobiles n'ont pas besoin de CORS : sans variable, aucun site tiers ne peut
/// appeler l'API depuis un navigateur.
pub fn cors_origins_from_env() -> Vec<HeaderValue> {
    std::env::var("PRICEDEX_CORS_ORIGINS")
        .unwrap_or_default()
        .split(',')
        .map(str::trim)
        .filter(|s| !s.is_empty())
        .filter_map(|s| HeaderValue::from_str(s).ok())
        .collect()
}

pub fn cors_layer(origins: Vec<HeaderValue>) -> CorsLayer {
    CorsLayer::new()
        .allow_origin(AllowOrigin::list(origins))
        .allow_methods([Method::GET, Method::POST])
        .allow_headers([header::AUTHORIZATION, header::CONTENT_TYPE])
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn tokens_are_long_and_stored_as_digests() {
        let a = new_token();
        let b = new_token();
        assert_ne!(a, b);
        assert!(a.starts_with("pdx_") && a.len() == 4 + 64);
        let digest = token_digest(&a);
        assert_eq!(digest.len(), 64);
        assert_ne!(digest, a);
        assert_eq!(digest, token_digest(&a));
    }

    #[test]
    fn rate_limiter_blocks_after_the_limit_and_resets() {
        let limiter = RateLimiter::new(3, Duration::from_secs(60));
        for _ in 0..3 {
            assert!(limiter.allows("k"));
            limiter.record("k");
        }
        assert!(!limiter.allows("k"));
        assert!(limiter.allows("other"));
        limiter.reset("k");
        assert!(limiter.allows("k"));
    }

    #[test]
    fn client_ip_ignores_addresses_written_by_the_caller() {
        let mut headers = HeaderMap::new();
        assert_eq!(client_ip_with_hops(&headers, 1), "unknown");
        // L'appelant invente « 1.2.3.4 » ; le proxy ajoute la vraie adresse à droite.
        headers.insert(
            "x-forwarded-for",
            HeaderValue::from_static("1.2.3.4, 203.0.113.7"),
        );
        assert_eq!(client_ip_with_hops(&headers, 1), "203.0.113.7");
        // Deux proxys de confiance (CDN puis répartiteur) : l'avant-dernier maillon.
        headers.insert(
            "x-forwarded-for",
            HeaderValue::from_static("1.2.3.4, 203.0.113.7, 10.0.0.1"),
        );
        assert_eq!(client_ip_with_hops(&headers, 2), "203.0.113.7");
        // Liste plus courte que prévu : le maillon le plus à gauche.
        assert_eq!(client_ip_with_hops(&headers, 9), "1.2.3.4");
    }
}
