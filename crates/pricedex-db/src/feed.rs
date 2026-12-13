//! Flux de prix quotidien PriceDex (`prices.json`).
//!
//! Généré chaque jour par GitHub Actions (`pricedex-pricefeed`) à partir de l'API TCGdex
//! (Cardmarket EUR + TCGplayer USD), publié gratuitement sur la branche `price-feed`,
//! puis appliqué hors-ligne dans la base SQLite de l'app via [`PriceDexDb::apply_price_feed`].

use chrono::{DateTime, Duration, Utc};
use pricedex_domain::{CardLanguage, Currency, ItemKind, PriceSource};
use rusqlite::{params, OptionalExtension};
use serde::{Deserialize, Serialize};

use crate::{DbError, PriceDexDb};

pub const PRICE_FEED_VERSION: u32 = 1;
const META_KEY: &str = "price_feed_generated_at";

/// Flux complet (format compact pour limiter la bande passante mobile).
#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct PriceFeed {
    pub version: u32,
    pub generated_at: DateTime<Utc>,
    pub source: String,
    pub entries: Vec<PriceFeedEntry>,
}

/// Prix d'une carte, en centimes. Champs abrégés : l=low, t=trend, a1/a7/a30=moyennes,
/// u=TCGplayer market (USD).
#[derive(Debug, Clone, Default, Serialize, Deserialize, PartialEq)]
pub struct PriceFeedEntry {
    #[serde(rename = "i")]
    pub catalog_id: String,
    #[serde(rename = "l", default, skip_serializing_if = "Option::is_none")]
    pub cm_low: Option<i64>,
    #[serde(rename = "t", default, skip_serializing_if = "Option::is_none")]
    pub cm_trend: Option<i64>,
    #[serde(rename = "a1", default, skip_serializing_if = "Option::is_none")]
    pub cm_avg1: Option<i64>,
    #[serde(rename = "a7", default, skip_serializing_if = "Option::is_none")]
    pub cm_avg7: Option<i64>,
    #[serde(rename = "a30", default, skip_serializing_if = "Option::is_none")]
    pub cm_avg30: Option<i64>,
    #[serde(rename = "u", default, skip_serializing_if = "Option::is_none")]
    pub tp_market_usd: Option<i64>,
}

impl PriceFeedEntry {
    /// Valeur de référence affichée (« cote ») : trend, sinon moyenne 7j, sinon prix plancher.
    pub fn reference_eur_cents(&self) -> Option<i64> {
        [self.cm_trend, self.cm_avg7, self.cm_avg1, self.cm_low]
            .into_iter()
            .flatten()
            .find(|c| *c > 0)
    }
}

/// Résultat de l'application d'un flux.
#[derive(Debug, Clone, Default, PartialEq)]
pub struct FeedApplyStats {
    pub cards_updated: usize,
    pub quotes_inserted: usize,
    pub skipped_already_applied: bool,
}

impl PriceDexDb {
    /// Date du dernier flux appliqué (RFC 3339), si disponible.
    pub fn price_feed_generated_at(&self) -> Result<Option<String>, DbError> {
        let conn = self.lock()?;
        conn.query_row(
            "SELECT value FROM schema_meta WHERE key = ?1",
            params![META_KEY],
            |r| r.get(0),
        )
        .optional()
        .map_err(DbError::from)
    }

    /// Applique un flux de prix dans une transaction unique (rapide même sur mobile).
    /// Idempotent : un flux déjà appliqué ou plus ancien que le dernier appliqué est ignoré.
    pub fn apply_price_feed(&self, feed: &PriceFeed) -> Result<FeedApplyStats, DbError> {
        let stamp = feed.generated_at.to_rfc3339();
        if let Some(prev) = self.price_feed_generated_at()? {
            let is_stale = DateTime::parse_from_rfc3339(&prev)
                .map(|dt| dt.with_timezone(&Utc) >= feed.generated_at)
                .unwrap_or(prev == stamp);
            if is_stale {
                return Ok(FeedApplyStats {
                    skipped_already_applied: true,
                    ..Default::default()
                });
            }
        }

        let mut conn = self.lock()?;
        let tx = conn.transaction()?;
        let mut stats = FeedApplyStats::default();
        let now = feed.generated_at;
        let card = ItemKind::Card.as_str();
        let fr = CardLanguage::Fr.as_str();
        let en = CardLanguage::En.as_str();
        let eur = Currency::Eur.as_str();
        let usd = Currency::Usd.as_str();
        let trend_src = PriceSource::CardmarketTrend.as_str();
        let floor_src = PriceSource::CardmarketFloorNm.as_str();
        let tp_src = PriceSource::TcgPlayerMarket.as_str();

        {
            let mut finish_stmt = tx.prepare("SELECT default_finish FROM cards WHERE id = ?1")?;
            let mut older_stmt = tx.prepare(
                "SELECT 1 FROM price_quotes WHERE item_kind = ?1 AND catalog_id = ?2 \
                 AND language = ?3 AND graded_key IS NULL AND recorded_at < ?4 LIMIT 1",
            )?;
            let mut insert = tx.prepare(
                "INSERT INTO price_quotes (item_kind, catalog_id, language, finish, graded_key, \
                 source, price_cents, currency, sales_30d, recorded_at) \
                 VALUES (?1, ?2, ?3, ?4, NULL, ?5, ?6, ?7, ?8, ?9)",
            )?;

            for e in &feed.entries {
                let finish: Option<String> = finish_stmt
                    .query_row(params![e.catalog_id], |r| r.get(0))
                    .optional()?;
                let Some(finish) = finish else { continue };
                let mut touched = false;

                // Historique : on reconstitue J-30 et J-7 uniquement si la base n'a pas déjà
                // de vraies cotations plus anciennes (évite de dupliquer chaque jour).
                for (avg, days, threshold) in [(e.cm_avg30, 30, 20), (e.cm_avg7, 7, 5)] {
                    let Some(cents) = avg.filter(|c| *c > 0) else { continue };
                    let cutoff = (now - Duration::days(threshold)).to_rfc3339();
                    let has_older = older_stmt
                        .query_row(params![card, e.catalog_id, fr, cutoff], |_| Ok(()))
                        .optional()?
                        .is_some();
                    if !has_older {
                        let at = (now - Duration::days(days)).to_rfc3339();
                        insert.execute(params![card, e.catalog_id, fr, finish, trend_src, cents, eur, 0, at])?;
                        stats.quotes_inserted += 1;
                    }
                }

                // Prix plancher juste avant la cote, pour que la cote (trend) reste la plus récente.
                if let Some(low) = e.cm_low.filter(|c| *c > 0) {
                    let at = (now - Duration::seconds(1)).to_rfc3339();
                    insert.execute(params![card, e.catalog_id, fr, finish, floor_src, low, eur, 0, at])?;
                    stats.quotes_inserted += 1;
                    touched = true;
                }
                if let Some(reference) = e.reference_eur_cents() {
                    insert.execute(params![card, e.catalog_id, fr, finish, trend_src, reference, eur, 0, now.to_rfc3339()])?;
                    stats.quotes_inserted += 1;
                    touched = true;
                }
                if let Some(usd_cents) = e.tp_market_usd.filter(|c| *c > 0) {
                    insert.execute(params![card, e.catalog_id, en, finish, tp_src, usd_cents, usd, 0, now.to_rfc3339()])?;
                    stats.quotes_inserted += 1;
                    touched = true;
                }
                if touched {
                    stats.cards_updated += 1;
                }
            }
        }

        tx.execute(
            "INSERT INTO schema_meta(key, value) VALUES (?1, ?2) \
             ON CONFLICT(key) DO UPDATE SET value = excluded.value",
            params![META_KEY, stamp],
        )?;
        tx.commit()?;
        Ok(stats)
    }

    /// Variante JSON pour les bindings mobiles.
    pub fn apply_price_feed_json(&self, json: &str) -> Result<FeedApplyStats, DbError> {
        let feed: PriceFeed = serde_json::from_str(json)
            .map_err(|e| DbError::CorruptData(format!("flux de prix invalide : {e}")))?;
        if feed.version > PRICE_FEED_VERSION {
            return Err(DbError::CorruptData(format!(
                "version de flux {} non supportée",
                feed.version
            )));
        }
        self.apply_price_feed(&feed)
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::seed::seed_pokemon_starter_catalog;
    use pricedex_domain::CardFinish;

    #[test]
    fn applies_feed_once_and_builds_history() {
        let db = PriceDexDb::open_in_memory().unwrap();
        seed_pokemon_starter_catalog(&db).unwrap();
        let id = db.list_all_cards(1).unwrap()[0].id.clone();
        let feed = PriceFeed {
            version: 1,
            generated_at: Utc::now(),
            source: "test".into(),
            entries: vec![PriceFeedEntry {
                catalog_id: id.clone(),
                cm_low: Some(19800),
                cm_trend: Some(31449),
                cm_avg7: Some(33719),
                cm_avg30: Some(30808),
                tp_market_usd: Some(29887),
                ..Default::default()
            }],
        };
        let json = serde_json::to_string(&feed).unwrap();
        let stats = db.apply_price_feed_json(&json).unwrap();
        assert_eq!(stats.cards_updated, 1);
        assert!(!stats.skipped_already_applied);

        let latest = db
            .latest_price_quote(ItemKind::Card, &id, CardLanguage::Fr, CardFinish::Normal, None)
            .unwrap()
            .unwrap();
        assert_eq!(latest.price_cents, 31449);

        let again = db.apply_price_feed_json(&json).unwrap();
        assert!(again.skipped_already_applied);
        assert!(db.price_feed_generated_at().unwrap().is_some());
    }
}
