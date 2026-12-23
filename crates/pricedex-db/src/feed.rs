//! Flux de prix quotidien PriceDex (`prices.json`).
//!
//! Généré chaque jour par GitHub Actions (`pricedex-pricefeed`) à partir de l'API TCGdex
//! (Cardmarket EUR + TCGplayer USD), publié gratuitement sur la branche `price-feed`,
//! puis appliqué hors-ligne dans la base SQLite de l'app via [`PriceDexDb::apply_price_feed`].

use std::collections::{BTreeMap, HashSet};

use chrono::{DateTime, Duration, Utc};
use pricedex_domain::{CardFinish, CardLanguage, Currency, ItemKind, KnownPrices, PriceConfidence, PriceSource};
use rusqlite::{params, OptionalExtension, Transaction};
use serde::{Deserialize, Serialize};

use crate::accuracy::PriceAccuracy;
use crate::{DbError, PriceDexDb};

pub const PRICE_FEED_VERSION: u32 = 1;
const META_KEY: &str = "price_feed_generated_at";
/// Posé quand le catalogue change : les cartes arrivées depuis n'ont pas la cote du jour.
pub(crate) const NEW_CARDS_KEY: &str = "price_feed_misses_new_cards";

/// Flux complet (format compact pour limiter la bande passante mobile).
#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct PriceFeed {
    pub version: u32,
    pub generated_at: DateTime<Utc>,
    pub source: String,
    /// Langue dont ce sont les cotes, pour un fichier à part (`prices-cn.json`). Absente du flux principal.
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub language: Option<String>,
    /// Écart mesuré entre les cotes et les ventes des derniers jours.
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub accuracy: Option<PriceAccuracy>,
    pub entries: Vec<PriceFeedEntry>,
}

/// Dernier écart mesuré, en JSON.
const ACCURACY_KEY: &str = "price_accuracy";

/// Date du flux dont viennent les niveaux de confiance : une app qui les découvre les lit dans le flux du
/// jour, déjà appliqué.
fn confidence_key(language: Option<&str>) -> String {
    format!("{}_confidence", stamp_key(language))
}

/// Où est gardée la date du dernier flux appliqué : celui d'une langue ajoutée a la sienne.
pub(crate) fn stamp_key(language: Option<&str>) -> String {
    language.map_or_else(|| META_KEY.to_string(), |l| format!("{META_KEY}_{l}"))
}

/// Prix d'une carte ou d'un scellé, en centimes. Champs abrégés : l=low, t=trend,
/// a1/a7/a30=moyennes des ventes, u=TCGplayer market (USD). Les champs ajoutés depuis la
/// version 1 sont facultatifs : une version plus ancienne de l'app les ignore.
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
    /// Cote Cardmarket (trend) de la version reverse, pour une carte qui existe aussi en normale.
    #[serde(rename = "rt", default, skip_serializing_if = "Option::is_none")]
    pub cm_reverse_trend: Option<i64>,
    /// Fin de l'adresse de la carte sur Cardmarket : « Vivid-Voltage/Pikachu-VMAX-VIV44 ».
    /// (« k » a servi aux identifiants pokemontcg.io, que lisent les versions jusqu'à 0.14.0.)
    #[serde(rename = "c", default, skip_serializing_if = "Option::is_none")]
    pub cm_path: Option<String>,
    /// Identifiant du produit sur Cardmarket. `0` : l'ancien lien était faux et aucun autre n'est
    /// connu ; l'app oublie alors les cotes de l'ancienne fiche.
    #[serde(rename = "p", default, skip_serializing_if = "Option::is_none")]
    pub cm_product_id: Option<i64>,
    /// Nom exact du produit sur Cardmarket (scellés), pour une recherche qui le trouve.
    #[serde(rename = "n", default, skip_serializing_if = "Option::is_none")]
    pub cm_name: Option<String>,
    /// Identifiant du produit sur TCGplayer.
    #[serde(rename = "tp", default, skip_serializing_if = "Option::is_none")]
    pub tcgplayer_id: Option<i64>,
    /// Autres versions imprimées de la carte (code de finition → prix TCGplayer en centimes de dollar, 0
    /// sans vente connue). Vide : la carte n'existe qu'en une version. Absent : on ne sait pas.
    #[serde(rename = "x", default, skip_serializing_if = "Option::is_none")]
    pub versions: Option<BTreeMap<String, i64>>,
    /// Cotes Cardmarket des versions qui ont leur propre fiche (code de finition → centimes d'euro).
    #[serde(rename = "y", default, skip_serializing_if = "BTreeMap::is_empty")]
    pub version_quotes: BTreeMap<String, i64>,
    /// `true` : la tendance publiée par Cardmarket était aberrante, `t` contient la médiane des
    /// autres prix (voir [`PriceFeedEntry::correct_outliers`]).
    #[serde(rename = "e", default, skip_serializing_if = "std::ops::Not::not")]
    pub estimated: bool,
}

/// Écart (dans un sens ou dans l'autre) au-delà duquel une tendance est jugée aberrante face à
/// la médiane d'au moins deux autres prix.
const OUTLIER_FACTOR: f64 = 3.0;
/// Même seuil quand un seul autre prix est connu : il faut un écart bien plus net.
const OUTLIER_FACTOR_SINGLE: f64 = 10.0;
/// Sous 1 €, quelques centimes suffisent à tripler un prix : on ne corrige pas.
const OUTLIER_MIN_CENTS: i64 = 100;
/// Même taux de secours que `FxRates::default` (1 € = 1,08 $).
const USD_PER_EUR: f64 = 1.08;

/// Prix TCGplayer (centimes de dollar) ramené en centimes d'euro, pour comparer des ordres de
/// grandeur.
pub fn usd_to_eur_cents(usd_cents: i64) -> i64 {
    (usd_cents as f64 / USD_PER_EUR).round() as i64
}

/// Médiane des prix de comparaison si elle contredit nettement `trend`, sinon `None`.
///
/// Cardmarket publie parfois une tendance de 0,02 € pour une carte à plusieurs centaines d'euros,
/// ou l'inverse après une vente atypique. Les moyennes des ventes sur 7 et 30 jours et le prix
/// TCGplayer servent de témoins.
pub fn outlier_correction(trend: i64, witnesses: &[Option<i64>]) -> Option<i64> {
    let mut known: Vec<i64> = witnesses.iter().flatten().copied().filter(|c| *c > 0).collect();
    known.sort_unstable();
    let n = known.len();
    if trend <= 0 || n == 0 {
        return None;
    }
    let median = if n % 2 == 1 { known[n / 2] } else { (known[n / 2 - 1] + known[n / 2]) / 2 };
    let factor = if n == 1 { OUTLIER_FACTOR_SINGLE } else { OUTLIER_FACTOR };
    let (high, low) = (trend.max(median) as f64, trend.min(median).max(1) as f64);
    (trend.max(median) >= OUTLIER_MIN_CENTS && high / low > factor).then_some(median)
}

/// « 9 999,99 » ou « 999,00 » : prix qu'un vendeur affiche quand il ne veut pas vendre.
fn looks_like_placeholder(cents: i64) -> bool {
    let units = cents / 100;
    units >= 999 && units.to_string().bytes().all(|digit| digit == b'9') && matches!(cents % 100, 0 | 99)
}

impl PriceFeedEntry {
    /// Valeur de référence affichée (« cote ») : trend, sinon moyenne 7j, sinon prix plancher.
    pub fn reference_eur_cents(&self) -> Option<i64> {
        self.reference().map(|(cents, _)| cents)
    }

    /// Cote affichée et `true` s'il s'agit d'une estimation : la tendance Cardmarket quand elle est
    /// plausible, la médiane des autres prix quand elle est aberrante.
    pub fn reference(&self) -> Option<(i64, bool)> {
        if let Some(trend) = self.cm_trend.filter(|c| *c > 0) {
            if self.estimated {
                return Some((trend, true));
            }
            let witnesses = [self.cm_avg7, self.cm_avg30, self.tp_market_usd.map(usd_to_eur_cents)];
            // Un témoin seul ne l'emporte pas si le prix plancher donne raison à la tendance.
            let alone = witnesses.iter().flatten().count() == 1;
            let gap = |a: i64, b: i64| a.max(b) as f64 / a.min(b).max(1) as f64;
            let backed = |median: i64| {
                alone && self.cm_low.is_some_and(|low| low > 0 && gap(low, trend) < gap(low, median))
            };
            return Some(match outlier_correction(trend, &witnesses).filter(|median| !backed(*median)) {
                Some(median) => (median, true),
                None => (trend, false),
            });
        }
        [self.cm_avg7, self.cm_avg1, self.cm_low]
            .into_iter()
            .flatten()
            .find(|c| *c > 0)
            .map(|c| (c, false))
    }

    /// À quel point la cote de [`Self::reference`], ou à défaut le prix américain, colle aux ventes.
    pub fn confidence(&self) -> Option<PriceConfidence> {
        let us = self.tp_market_usd.filter(|c| *c > 0).map(usd_to_eur_cents);
        let Some((cents, estimated)) = self.reference() else {
            return PriceConfidence::UsMarket.of_other(us?);
        };
        if estimated {
            return PriceConfidence::Estimated.of_other(cents);
        }
        if self.cm_trend.is_none() && self.cm_avg7.is_none() && self.cm_avg1.is_none() {
            return PriceConfidence::AskingPrice.of_other(cents);
        }
        PriceConfidence::of_trend(&KnownPrices {
            trend: cents,
            low: self.cm_low,
            avg7: self.cm_avg7,
            avg30: self.cm_avg30,
            us,
        })
    }

    /// Retire les prix fictifs (« 9 999,99 € ») qu'aucun autre prix du même produit ne confirme : mieux
    /// vaut « sans prix » qu'un coffret à dix mille euros. Renvoie `true` si un prix a été retiré.
    pub fn drop_placeholders(&mut self) -> bool {
        let in_eur = [self.cm_low, self.cm_trend, self.cm_avg1, self.cm_avg7, self.cm_avg30, self.tp_market_usd.map(usd_to_eur_cents)];
        let raw = [self.cm_low, self.cm_trend, self.cm_avg1, self.cm_avg7, self.cm_avg30, self.tp_market_usd];
        let fake = |i: usize| raw[i].is_some_and(looks_like_placeholder);
        let confirmed = |i: usize| {
            (0..raw.len()).filter(|j| !fake(*j)).any(|j| {
                in_eur[i].zip(in_eur[j]).is_some_and(|(a, b)| {
                    a.min(b) > 0 && a.max(b) as f64 / a.min(b) as f64 <= OUTLIER_FACTOR
                })
            })
        };
        let dropped: Vec<bool> = (0..raw.len()).map(|i| fake(i) && !confirmed(i)).collect();
        let fields = [
            &mut self.cm_low, &mut self.cm_trend, &mut self.cm_avg1, &mut self.cm_avg7, &mut self.cm_avg30,
            &mut self.tp_market_usd,
        ];
        for (field, _) in fields.into_iter().zip(&dropped).filter(|(_, drop)| **drop) {
            *field = None;
        }
        dropped.contains(&true)
    }

    /// Remplace une tendance aberrante par l'estimation, à la source : le flux publié est alors
    /// juste aussi pour les versions de l'app qui ne savent pas la corriger.
    pub fn correct_outliers(&mut self) {
        if let Some((cents, true)) = self.reference() {
            self.cm_trend = Some(cents);
            self.estimated = true;
        }
    }
}

/// Range le niveau de confiance de chaque cote du flux.
fn store_confidence(tx: &Transaction, feed: &PriceFeed) -> Result<(), DbError> {
    let mut update =
        tx.prepare("UPDATE market_refs SET confidence = ?2 WHERE catalog_id = ?1 AND confidence IS NOT ?2")?;
    for e in &feed.entries {
        update.execute(params![e.catalog_id, e.confidence().map(PriceConfidence::as_str)])?;
    }
    tx.execute(
        "INSERT OR REPLACE INTO schema_meta (key, value) VALUES (?1, ?2)",
        params![confidence_key(feed.language.as_deref()), feed.generated_at.to_rfc3339()],
    )?;
    Ok(())
}

/// Garde l'écart mesuré ; un flux qui n'en a pas laisse le précédent, qui porte ses dates.
fn store_accuracy(tx: &Transaction, feed: &PriceFeed) -> Result<(), DbError> {
    if let Some(json) = feed.accuracy.as_ref().and_then(|a| serde_json::to_string(a).ok()) {
        tx.execute("INSERT OR REPLACE INTO schema_meta (key, value) VALUES (?1, ?2)", params![ACCURACY_KEY, json])?;
    }
    Ok(())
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
        self.applied_feed(None)
    }

    fn applied_feed(&self, language: Option<&str>) -> Result<Option<String>, DbError> {
        self.meta(&stamp_key(language))
    }

    fn meta(&self, key: &str) -> Result<Option<String>, DbError> {
        let conn = self.lock()?;
        let mut stmt = conn.prepare_cached("SELECT value FROM schema_meta WHERE key = ?1")?;
        stmt.query_row(params![key], |r| r.get(0)).optional().map_err(DbError::from)
    }

    /// À quel point la cote d'une carte ou d'un scellé colle aux ventes, d'après le dernier flux.
    pub fn price_confidence(&self, catalog_id: &str) -> Result<Option<PriceConfidence>, DbError> {
        let conn = self.lock()?;
        let mut stmt = conn.prepare_cached("SELECT confidence FROM market_refs WHERE catalog_id = ?1")?;
        let code: Option<Option<String>> = stmt.query_row(params![catalog_id], |r| r.get(0)).optional()?;
        Ok(code.flatten().and_then(|c| PriceConfidence::from_str_code(&c)))
    }

    /// Écart mesuré entre les cotes et les ventes, d'après le dernier flux qui le donne.
    pub fn price_accuracy(&self) -> Result<Option<PriceAccuracy>, DbError> {
        Ok(self.meta(ACCURACY_KEY)?.and_then(|json| serde_json::from_str(&json).ok()))
    }

    fn has_unquoted_new_cards(&self) -> Result<bool, DbError> {
        let conn = self.lock()?;
        let mut stmt = conn.prepare("SELECT 1 FROM schema_meta WHERE key = ?1")?;
        stmt.exists(params![NEW_CARDS_KEY]).map_err(DbError::from)
    }

    /// Applique un flux de prix dans une transaction unique (rapide même sur mobile).
    ///
    /// L'historique local n'est gardé que pour les produits suivis (collection, souhaits, alertes) :
    /// les autres n'ont que leur dernière cote, leur courbe vient de l'historique publié. Sans cela,
    /// la base grossirait de dizaines de Mo par jour.
    /// Idempotent : un flux déjà appliqué ou plus ancien que le dernier appliqué est ignoré.
    pub fn apply_price_feed(&self, feed: &PriceFeed) -> Result<FeedApplyStats, DbError> {
        let stamp = feed.generated_at.to_rfc3339();
        let language = feed.language.as_deref();
        // Le même flux revient après une mise à jour du catalogue : il ne cote que les nouvelles
        // cartes, les autres l'ont déjà été.
        let mut only_new_cards = false;
        if let Some(prev) = self.applied_feed(language)? {
            let is_stale = DateTime::parse_from_rfc3339(&prev)
                .map(|dt| dt.with_timezone(&Utc) >= feed.generated_at)
                .unwrap_or(prev == stamp);
            only_new_cards = language.is_none() && prev == stamp && self.has_unquoted_new_cards()?;
            if is_stale && !only_new_cards {
                let confidence_known = self.meta(&confidence_key(language))?.as_deref() == Some(stamp.as_str());
                let accuracy_known = feed.accuracy.is_none() || self.price_accuracy()? == feed.accuracy;
                if prev == stamp && !(confidence_known && accuracy_known) {
                    let mut conn = self.lock()?;
                    let tx = conn.transaction()?;
                    store_confidence(&tx, feed)?;
                    store_accuracy(&tx, feed)?;
                    tx.commit()?;
                }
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
        let sealed = ItemKind::Sealed.as_str();
        let fr = CardLanguage::Fr.as_str();
        let en = CardLanguage::En.as_str();
        let eur = Currency::Eur.as_str();
        let usd = Currency::Usd.as_str();
        let trend_src = PriceSource::CardmarketTrend.as_str();
        let estimate_src = PriceSource::CardmarketEstimate.as_str();
        let avg_src = PriceSource::CardmarketAverage.as_str();
        let floor_src = PriceSource::CardmarketFloorNm.as_str();
        let tp_src = PriceSource::TcgPlayerMarket.as_str();

        {
            let followed: HashSet<String> = tx
                .prepare(
                    "SELECT catalog_id FROM collection_entries UNION SELECT catalog_id FROM wishlist_items \
                     UNION SELECT catalog_id FROM price_alerts",
                )?
                .query_map([], |r| r.get(0))?
                .collect::<Result<_, _>>()?;
            let mut quoted_stmt =
                tx.prepare("SELECT 1 FROM price_quotes WHERE item_kind = ?1 AND catalog_id = ?2 LIMIT 1")?;
            let mut product_stmt = tx.prepare("SELECT cm_product_id FROM market_refs WHERE catalog_id = ?1")?;
            let mut forget_euros = tx.prepare(
                "DELETE FROM price_quotes WHERE item_kind = ?1 AND catalog_id = ?2 AND language = 'FR' \
                 AND graded_key IS NULL",
            )?;
            let mut forget_all = tx.prepare(
                "DELETE FROM price_quotes WHERE item_kind = ?1 AND catalog_id = ?2 AND language IN ('FR', 'EN') \
                 AND graded_key IS NULL",
            )?;
            let mut finish_stmt = tx.prepare("SELECT default_finish FROM cards WHERE id = ?1")?;
            let mut sealed_stmt = tx.prepare("SELECT 1 FROM sealed_products WHERE id = ?1")?;
            let mut refs_stmt = tx.prepare(
                "INSERT INTO market_refs (catalog_id, cm_path, cm_product_id, cm_name, tcgplayer_id) \
                 VALUES (?1, ?2, ?3, ?4, ?5) ON CONFLICT(catalog_id) DO UPDATE SET \
                 cm_path = COALESCE(excluded.cm_path, cm_path), \
                 cm_product_id = COALESCE(excluded.cm_product_id, cm_product_id), \
                 cm_name = COALESCE(excluded.cm_name, cm_name), \
                 tcgplayer_id = COALESCE(excluded.tcgplayer_id, tcgplayer_id)",
            )?;
            let mut older_stmt = tx.prepare(
                "SELECT 1 FROM price_quotes WHERE item_kind = ?1 AND catalog_id = ?2 \
                 AND language = ?3 AND graded_key IS NULL AND recorded_at < ?4 LIMIT 1",
            )?;
            let mut insert = tx.prepare(
                "INSERT INTO price_quotes (item_kind, catalog_id, language, finish, graded_key, \
                 source, price_cents, currency, sales_30d, recorded_at) \
                 VALUES (?1, ?2, ?3, ?4, NULL, ?5, ?6, ?7, ?8, ?9)",
            )?;
            let mut upsert_finish = tx.prepare(
                "INSERT INTO finish_quotes (item_kind, catalog_id, language, finish, graded_key, \
                 source, price_cents, currency, sales_30d, recorded_at) \
                 VALUES (?1, ?2, ?3, ?4, NULL, ?5, ?6, ?7, 0, ?8) \
                 ON CONFLICT (item_kind, catalog_id, language, finish, source) DO UPDATE SET \
                 price_cents = excluded.price_cents, currency = excluded.currency, \
                 recorded_at = excluded.recorded_at",
            )?;
            let mut versions_stmt = tx.prepare(
                "INSERT INTO market_refs (catalog_id, versions) VALUES (?1, ?2) \
                 ON CONFLICT(catalog_id) DO UPDATE SET versions = excluded.versions",
            )?;
            let mut forget_versions = tx.prepare(
                "DELETE FROM finish_quotes WHERE item_kind = ?1 AND catalog_id = ?2 AND language = ?3",
            )?;
            let reverse = CardFinish::ReverseHolo.as_str();

            let normal = CardFinish::Normal.as_str().to_string();
            for e in &feed.entries {
                let finish: Option<String> = finish_stmt
                    .query_row(params![e.catalog_id], |r| r.get(0))
                    .optional()?;
                let (kind, finish) = match finish {
                    Some(f) => (card, f),
                    None => {
                        let is_sealed = sealed_stmt
                            .query_row(params![e.catalog_id], |_| Ok(()))
                            .optional()?
                            .is_some();
                        if !is_sealed {
                            continue;
                        }
                        (sealed, normal.clone())
                    }
                };
                if only_new_cards && quoted_stmt.exists(params![kind, e.catalog_id])? {
                    continue;
                }
                let mut touched = false;

                // Carte passée d'une fiche Cardmarket à une autre : ses anciennes cotes sont celles
                // d'un autre produit.
                if let Some(new) = e.cm_product_id {
                    let old: Option<i64> = product_stmt
                        .query_row(params![e.catalog_id], |r| r.get(0))
                        .optional()?
                        .flatten();
                    if old.is_some_and(|old| old != new) {
                        forget_euros.execute(params![kind, e.catalog_id])?;
                        forget_versions.execute(params![kind, e.catalog_id, fr])?;
                    }
                }
                let quoted = e.reference().is_some() || e.tp_market_usd.is_some_and(|c| c > 0);
                if quoted && !followed.contains(&e.catalog_id) {
                    forget_all.execute(params![kind, e.catalog_id])?;
                }

                if e.cm_path.is_some()
                    || e.cm_product_id.is_some()
                    || e.cm_name.is_some()
                    || e.tcgplayer_id.is_some()
                {
                    refs_stmt.execute(params![
                        e.catalog_id,
                        e.cm_path,
                        e.cm_product_id,
                        e.cm_name,
                        e.tcgplayer_id
                    ])?;
                }

                // Amorce de la courbe : les moyennes des ventes 30 j et 7 j, placées à J-30 et
                // J-7, seulement si la base n'a pas déjà de cotations plus anciennes (évite de
                // les ajouter chaque jour). Source à part : ce ne sont pas des relevés du jour.
                // Celle de 7 jours d'abord : l'autre, plus ancienne, la ferait passer pour inutile.
                for (avg, days, threshold) in [(e.cm_avg7, 7, 5), (e.cm_avg30, 30, 20)] {
                    let Some(cents) = avg.filter(|c| *c > 0) else { continue };
                    let cutoff = (now - Duration::days(threshold)).to_rfc3339();
                    let has_older = older_stmt
                        .query_row(params![kind, e.catalog_id, fr, cutoff], |_| Ok(()))
                        .optional()?
                        .is_some();
                    if !has_older {
                        let at = (now - Duration::days(days)).to_rfc3339();
                        insert.execute(params![kind, e.catalog_id, fr, finish, avg_src, cents, eur, 0, at])?;
                        stats.quotes_inserted += 1;
                    }
                }

                // Prix plancher juste avant la cote, pour que la cote (trend) reste la plus récente.
                if let Some(low) = e.cm_low.filter(|c| *c > 0) {
                    let at = (now - Duration::seconds(1)).to_rfc3339();
                    insert.execute(params![kind, e.catalog_id, fr, finish, floor_src, low, eur, 0, at])?;
                    stats.quotes_inserted += 1;
                    touched = true;
                }
                if let Some((reference, estimated)) = e.reference() {
                    let src = if estimated { estimate_src } else { trend_src };
                    insert.execute(params![kind, e.catalog_id, fr, finish, src, reference, eur, 0, now.to_rfc3339()])?;
                    stats.quotes_inserted += 1;
                    touched = true;
                }
                if let Some(usd_cents) = e.tp_market_usd.filter(|c| *c > 0) {
                    insert.execute(params![kind, e.catalog_id, en, finish, tp_src, usd_cents, usd, 0, now.to_rfc3339()])?;
                    stats.quotes_inserted += 1;
                    touched = true;
                }
                // Les codes d'une version plus récente du flux sont ignorés.
                let known = |quotes: &BTreeMap<String, i64>| -> Vec<(&str, i64)> {
                    quotes
                        .iter()
                        .filter_map(|(code, cents)| Some((CardFinish::from_str_code(code)?.as_str(), *cents)))
                        .filter(|(code, _)| *code != finish)
                        .collect()
                };
                let mut version_quotes: Vec<(&str, &str, i64, &str, &str)> = Vec::new();
                if kind == card {
                    if let Some(versions) = &e.versions {
                        let printed = known(versions);
                        let codes: Vec<&str> = printed.iter().map(|(code, _)| *code).collect();
                        versions_stmt.execute(params![e.catalog_id, codes.join(",")])?;
                        for language in [en, fr] {
                            forget_versions.execute(params![card, e.catalog_id, language])?;
                        }
                        version_quotes.extend(printed.into_iter().map(|(code, cents)| (en, code, cents, usd, tp_src)));
                    }
                    if let Some(rev) = e.cm_reverse_trend.filter(|_| finish != reverse) {
                        version_quotes.push((fr, reverse, rev, eur, trend_src));
                    }
                    let own = known(&e.version_quotes);
                    version_quotes.extend(own.into_iter().map(|(code, cents)| (fr, code, cents, eur, trend_src)));
                }
                for (language, code, cents, currency, src) in version_quotes.into_iter().filter(|q| q.2 > 0) {
                    upsert_finish.execute(params![
                        card,
                        e.catalog_id,
                        language,
                        code,
                        src,
                        cents,
                        currency,
                        now.to_rfc3339()
                    ])?;
                    stats.quotes_inserted += 1;
                    touched |= language == fr;
                }
                if touched {
                    stats.cards_updated += 1;
                }
            }
        }

        store_confidence(&tx, feed)?;
        store_accuracy(&tx, feed)?;
        tx.execute(
            "INSERT INTO schema_meta(key, value) VALUES (?1, ?2) \
             ON CONFLICT(key) DO UPDATE SET value = excluded.value",
            params![stamp_key(language), stamp],
        )?;
        if language.is_none() {
            tx.execute("DELETE FROM schema_meta WHERE key = ?1", params![NEW_CARDS_KEY])?;
        }
        tx.commit()?;
        // Rend la place des anciens relevés (une seule fois en pratique : ensuite la base est stable).
        // Les prix sont déjà enregistrés : un téléphone trop plein pour ce ménage n'est pas une erreur.
        let pages = |name: &str| {
            conn.query_row(&format!("PRAGMA {name}"), [], |r| r.get::<_, i64>(0)).unwrap_or_default()
        };
        let (free, total, size) = (pages("freelist_count"), pages("page_count"), pages("page_size"));
        if free * 3 > total && free * size > 20_000_000 {
            let _ = conn.execute_batch("VACUUM");
        }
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

    #[test]
    fn applies_feed_once_and_builds_history() {
        let db = PriceDexDb::open_in_memory().unwrap();
        seed_pokemon_starter_catalog(&db).unwrap();
        let id = db.list_all_cards(1).unwrap()[0].id.clone();
        let feed = PriceFeed {
            version: 1,
            generated_at: Utc::now(),
            source: "test".into(),
            language: None,
            accuracy: None,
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

        // Une app mise à jour découvre les niveaux de confiance dans le flux du jour, déjà appliqué.
        let product = PriceFeed {
            generated_at: feed.generated_at + Duration::seconds(1),
            entries: vec![PriceFeedEntry { cm_product_id: Some(7), ..feed.entries[0].clone() }],
            ..feed
        };
        db.apply_price_feed(&product).unwrap();
        assert_eq!(db.price_confidence(&id).unwrap(), Some(PriceConfidence::Confirmed));
        let forget = "UPDATE market_refs SET confidence = NULL; \
                      DELETE FROM schema_meta WHERE key = 'price_feed_generated_at_confidence'";
        db.lock().unwrap().execute_batch(forget).unwrap();
        let quotes = || db.price_history(ItemKind::Card, &id, CardLanguage::Fr, None).unwrap().len();
        let before = quotes();
        assert!(db.apply_price_feed(&product).unwrap().skipped_already_applied);
        assert_eq!(db.price_confidence(&id).unwrap(), Some(PriceConfidence::Confirmed));
        assert_eq!(quotes(), before);

        let again = db.apply_price_feed_json(&json).unwrap();
        assert!(again.skipped_already_applied);
        assert!(db.price_feed_generated_at().unwrap().is_some());
    }

    #[test]
    fn only_followed_items_keep_their_history() {
        let db = PriceDexDb::open_in_memory().unwrap();
        seed_pokemon_starter_catalog(&db).unwrap();
        let ids: Vec<String> = db.list_all_cards(2).unwrap().into_iter().map(|c| c.id).collect();
        db.lock()
            .unwrap()
            .execute(
                "INSERT INTO wishlist_items (catalog_id, created_at) VALUES (?1, '2026-01-01')",
                params![ids[0]],
            )
            .unwrap();
        let apply = |days: i64, product: i64, trend: Option<i64>| {
            let entries = ids
                .iter()
                .map(|id| PriceFeedEntry {
                    catalog_id: id.clone(),
                    cm_trend: trend,
                    cm_avg7: trend,
                    cm_avg30: trend,
                    tp_market_usd: Some(500),
                    cm_product_id: Some(product),
                    ..Default::default()
                })
                .collect();
            let generated_at = Utc::now() - Duration::days(days);
            let feed = PriceFeed { version: 1, generated_at, source: "test".into(), language: None, accuracy: None, entries };
            db.apply_price_feed(&feed).unwrap();
        };
        let count = |id: &str| db.price_history(ItemKind::Card, id, CardLanguage::Fr, None).unwrap().len();
        apply(3, 7, Some(1_000));
        apply(2, 7, Some(1_100));
        apply(1, 7, Some(1_200));
        // Suivie : trois relevés et l'amorce (moyennes à 30 et 7 jours). Sinon : le dernier relevé et
        // l'amorce.
        assert_eq!((count(&ids[0]), count(&ids[1])), (5, 3));

        // L'ancienne fiche était fausse et aucune autre n'est connue : ses cotes sont oubliées.
        apply(0, 0, None);
        assert_eq!((count(&ids[0]), count(&ids[1])), (0, 0));
        let usd = db
            .latest_price_quote(ItemKind::Card, &ids[0], CardLanguage::En, CardFinish::Normal, None)
            .unwrap();
        assert_eq!(usd.unwrap().price_cents, 500);
        assert_eq!(db.market_refs(&ids[0]).unwrap().cardmarket_product_id, None);
    }

    #[test]
    fn cards_arrived_after_the_daily_prices_are_quoted_from_the_same_feed() {
        let db = PriceDexDb::open_in_memory().unwrap();
        seed_pokemon_starter_catalog(&db).unwrap();
        let mut entry = PriceFeedEntry {
            catalog_id: db.list_all_cards(1).unwrap()[0].id.clone(),
            cm_trend: Some(1_000),
            ..Default::default()
        };
        let known = entry.catalog_id.clone();
        let mut entries = vec![entry.clone()];
        entry.catalog_id = "pkmn-me09-1".into();
        entries.push(entry);
        let feed = PriceFeed { version: 1, generated_at: Utc::now(), source: "test".into(), language: None, accuracy: None, entries };
        assert_eq!(db.apply_price_feed(&feed).unwrap().cards_updated, 1);

        let update: crate::catalog_update::CatalogUpdate = serde_json::from_str(
            r#"{"v":1,"revision":"r1",
                "sets":[{"i":"pkmn-me09","c":"ME09","f":"Neuve","e":"New","s":"Méga","t":1}],
                "cards":[{"i":"pkmn-me09-1","s":"pkmn-me09","n":"1/1","f":"Abo","e":"Ekans"}]}"#,
        )
        .unwrap();
        db.apply_catalog_update(&update).unwrap();
        assert_eq!(db.apply_price_feed(&feed).unwrap().cards_updated, 1, "la nouvelle carte seulement");
        let count = |id: &str| db.price_history(ItemKind::Card, id, CardLanguage::Fr, None).unwrap().len();
        assert_eq!((count(&known), count("pkmn-me09-1")), (1, 1));
        assert!(db.apply_price_feed(&feed).unwrap().skipped_already_applied);
    }

    #[test]
    fn a_price_nobody_means_is_dropped() {
        let entry = |low, trend, usd| PriceFeedEntry {
            cm_low: low,
            cm_trend: trend,
            tp_market_usd: usd,
            ..Default::default()
        };
        // Coffret dont la seule offre est à 9 999,99 €.
        let mut alone = entry(Some(999_999), None, None);
        assert!(alone.drop_placeholders());
        assert_eq!(alone.reference_eur_cents(), None);
        // Offre fictive à côté d'une vraie tendance : la tendance reste.
        let mut mixed = entry(Some(99_999), Some(9_000), None);
        assert!(mixed.drop_placeholders());
        assert_eq!((mixed.cm_low, mixed.cm_trend), (None, Some(9_000)));
        // Un produit qui vaut vraiment autour de 1 000 € garde ses prix, comme un prix ordinaire.
        assert!(!entry(Some(99_900), Some(88_345), Some(142_500)).drop_placeholders());
        assert!(!entry(Some(199_999), None, None).drop_placeholders());
    }

    #[test]
    fn absurd_trends_are_replaced_by_the_median_of_other_prices() {
        let entry = |t, a7, a30, u| PriceFeedEntry {
            cm_trend: Some(t),
            cm_avg7: a7,
            cm_avg30: a30,
            tp_market_usd: u,
            ..Default::default()
        };
        // M-Rayquaza EX 98/98, relevé le 21/12/2026 : tendance publiée à 0,02 €.
        let ray = entry(2, Some(31_886), Some(104_237), Some(110_121));
        assert_eq!(ray.reference(), Some((101_964, true)));
        // Kyogre ex 94/101 : tendance gonflée par une vente atypique.
        let kyogre = entry(86_697, Some(7_299), Some(57_262), Some(28_000));
        assert_eq!(kyogre.reference(), Some((25_926, true)));
        // Une vraie hausse (x2) reste une cote normale.
        let rising = entry(20_000, Some(16_000), Some(10_000), Some(11_000));
        assert_eq!(rising.reference(), Some((20_000, false)));
        // Bruit sous 1 € : pas de correction.
        assert_eq!(entry(2, Some(10), Some(12), None).reference(), Some((2, false)));
        // Un seul témoin : seul un écart énorme est corrigé.
        assert_eq!(entry(2, None, None, Some(69_000)).reference(), Some((63_889, true)));
        assert_eq!(entry(1_000, None, None, Some(5_000)).reference(), Some((1_000, false)));
        // Display Néo Genesis : une annonce américaine à 50 009,99 $ contre une tendance à 1 284,84 €,
        // que le prix plancher confirme.
        let mut display = entry(128_484, None, None, Some(5_000_999));
        display.cm_low = Some(90_000);
        assert_eq!(display.reference(), Some((128_484, false)));

        // Corrigée à la source, la valeur ne change plus et reste marquée comme estimation.
        let mut fixed = ray.clone();
        fixed.correct_outliers();
        assert_eq!(fixed.reference(), Some((101_964, true)));
        let json = serde_json::to_string(&fixed).unwrap();
        assert!(json.contains("\"e\":true"));
        assert!(!serde_json::to_string(&rising).unwrap().contains("\"e\""));
    }

    #[test]
    fn corrected_quotes_are_stored_as_estimates() {
        let db = PriceDexDb::open_in_memory().unwrap();
        seed_pokemon_starter_catalog(&db).unwrap();
        let card = db.list_all_cards(1).unwrap()[0].clone();
        let feed = PriceFeed {
            version: 1,
            generated_at: Utc::now(),
            source: "test".into(),
            language: None,
            accuracy: None,
            entries: vec![PriceFeedEntry {
                catalog_id: card.id.clone(),
                cm_trend: Some(2),
                cm_avg7: Some(20_000),
                cm_avg30: Some(22_000),
                ..Default::default()
            }],
        };
        db.apply_price_feed(&feed).unwrap();
        let q = db
            .latest_price_quote(ItemKind::Card, &card.id, CardLanguage::Fr, card.default_finish, None)
            .unwrap()
            .unwrap();
        assert_eq!((q.price_cents, q.source), (21_000, PriceSource::CardmarketEstimate));
    }

    #[test]
    fn reverse_price_is_kept_apart_from_the_card_history() {
        let db = PriceDexDb::open_in_memory().unwrap();
        seed_pokemon_starter_catalog(&db).unwrap();
        let card = db.list_all_cards(1).unwrap()[0].clone();
        assert_ne!(card.default_finish, CardFinish::ReverseHolo);
        let feed = |at: DateTime<Utc>, reverse: i64| PriceFeed {
            version: 1,
            generated_at: at,
            source: "test".into(),
            language: None,
            accuracy: None,
            entries: vec![PriceFeedEntry {
                catalog_id: card.id.clone(),
                cm_trend: Some(19),
                cm_reverse_trend: Some(reverse),
                ..Default::default()
            }],
        };
        db.apply_price_feed(&feed(Utc::now() - Duration::days(1), 38))
            .unwrap();
        db.apply_price_feed(&feed(Utc::now(), 41)).unwrap();

        // La reverse a sa propre cote, mise à jour sur place.
        let quote = |finish| {
            db.latest_price_quote(ItemKind::Card, &card.id, CardLanguage::Fr, finish, None)
                .unwrap()
                .unwrap()
        };
        let reverse = quote(CardFinish::ReverseHolo);
        assert_eq!(
            (reverse.finish, reverse.price_cents),
            (CardFinish::ReverseHolo, 41)
        );
        assert_eq!(quote(card.default_finish).price_cents, 19);
        let finishes = db
            .finish_quotes(ItemKind::Card, &card.id, CardLanguage::Fr)
            .unwrap();
        assert_eq!(finishes.len(), 1);

        // L'historique de la carte ne mélange pas les deux finitions.
        let history = db
            .price_history(ItemKind::Card, &card.id, CardLanguage::Fr, None)
            .unwrap();
        assert!(history
            .iter()
            .all(|q| q.price_cents != 38 && q.price_cents != 41));

        // Une finition sans cote propre retombe sur la cote de la carte.
        assert_eq!(quote(CardFinish::Holo).price_cents, 19);
    }

    #[test]
    fn each_printed_version_has_its_own_price() {
        let db = PriceDexDb::open_in_memory().unwrap();
        seed_pokemon_starter_catalog(&db).unwrap();
        let card = db.get_card("pkmn-base1-4").unwrap().unwrap();
        let apply = |days: i64, versions: &[(&str, i64)]| {
            let entry = PriceFeedEntry {
                catalog_id: card.id.clone(),
                cm_trend: Some(40_000),
                versions: Some(versions.iter().map(|(code, cents)| (code.to_string(), *cents)).collect()),
                ..Default::default()
            };
            let generated_at = Utc::now() - Duration::days(days);
            let feed = PriceFeed { version: 1, generated_at, source: "test".into(), language: None, accuracy: None, entries: vec![entry] };
            db.apply_price_feed(&feed).unwrap();
        };
        let quote = |finish| {
            let q = db.latest_price_quote(ItemKind::Card, &card.id, CardLanguage::Fr, finish, None).unwrap().unwrap();
            (q.price_cents, q.currency)
        };
        // « holo » est la version du catalogue ; « 3d » viendrait d'une version plus récente du flux.
        apply(1, &[("first_edition", 900_000), ("master_ball", 0), ("holo", 5), ("3d", 7)]);
        let known = |db: &PriceDexDb| db.market_refs(&card.id).unwrap().versions;
        assert_eq!(known(&db), Some(vec![CardFinish::FirstEdition, CardFinish::MasterBall]));
        assert_eq!(quote(CardFinish::FirstEdition), (900_000, Currency::Usd));
        assert_eq!(quote(card.default_finish), (40_000, Currency::Eur));

        // Une version retirée du flux n'est plus proposée, et son prix est oublié.
        apply(0, &[]);
        assert_eq!(known(&db), Some(vec![]));
        assert_eq!(quote(CardFinish::FirstEdition), (40_000, Currency::Eur));
    }

    /// La reverse cotée un jour par Cardmarket disparaît quand le flux ne la donne plus, ou quand la
    /// carte change de fiche : son prix serait celui d'un autre jour ou d'un autre produit.
    #[test]
    fn a_reverse_price_does_not_outlive_its_source() {
        let db = PriceDexDb::open_in_memory().unwrap();
        seed_pokemon_starter_catalog(&db).unwrap();
        let id = "pkmn-base1-4";
        let apply = |days: i64, product: i64, reverse: Option<i64>, versions: Option<BTreeMap<String, i64>>| {
            let entry = PriceFeedEntry {
                catalog_id: id.into(),
                cm_product_id: Some(product),
                cm_trend: Some(40_000),
                cm_reverse_trend: reverse,
                versions,
                ..Default::default()
            };
            let generated_at = Utc::now() - Duration::days(days);
            db.apply_price_feed(&PriceFeed { version: 1, generated_at, source: "test".into(), language: None, accuracy: None, entries: vec![entry] })
                .unwrap();
            db.finish_quotes(ItemKind::Card, id, CardLanguage::Fr).unwrap().len()
        };
        assert_eq!(apply(4, 1, Some(500), None), 1);
        assert_eq!(apply(3, 1, None, None), 1, "un flux qui n'en dit rien ne l'efface pas");
        assert_eq!(apply(2, 1, None, Some(BTreeMap::new())), 0);
        assert_eq!(apply(1, 1, Some(600), None), 1);
        assert_eq!(apply(0, 2, None, None), 0);
    }

    /// Une version que Cardmarket vend sur sa propre fiche prend sa cote en euros ; le prix américain ne
    /// sert qu'à défaut.
    #[test]
    fn a_version_prefers_its_own_cardmarket_quote() {
        let db = PriceDexDb::open_in_memory().unwrap();
        seed_pokemon_starter_catalog(&db).unwrap();
        let id = "pkmn-base1-4";
        let apply = |days: i64, euros: &[(&str, i64)]| {
            let map = |list: &[(&str, i64)]| list.iter().map(|(c, v)| (c.to_string(), *v)).collect::<BTreeMap<_, _>>();
            let entry = PriceFeedEntry {
                catalog_id: id.into(),
                cm_trend: Some(100),
                versions: Some(map(&[("poke_ball", 250), ("master_ball", 4_500)])),
                version_quotes: map(euros),
                ..Default::default()
            };
            let feed = PriceFeed {
                version: 1,
                generated_at: Utc::now() - Duration::days(days),
                source: "test".into(),
                language: None,
            accuracy: None,
                entries: vec![entry],
            };
            // Le champ passe par le JSON publié, et n'y est pas quand il est vide.
            let json = serde_json::to_string(&feed).unwrap();
            assert_eq!(json.contains("\"y\""), !euros.is_empty());
            db.apply_price_feed_json(&json).unwrap();
            [CardFinish::PokeBall, CardFinish::MasterBall].map(|finish| {
                let q = db.latest_price_quote(ItemKind::Card, id, CardLanguage::Fr, finish, None).unwrap().unwrap();
                (q.price_cents, q.currency)
            })
        };
        let both = apply(1, &[("poke_ball", 120), ("master_ball", 3_300), ("3d", 9)]);
        assert_eq!(both, [(120, Currency::Eur), (3_300, Currency::Eur)]);
        // Cote disparue du flux : retour au prix américain, pas à la cote de la veille.
        assert_eq!(apply(0, &[("poke_ball", 130)]), [(130, Currency::Eur), (4_500, Currency::Usd)]);
    }

    #[test]
    fn sealed_products_get_their_cardmarket_quote_and_links() {
        use pricedex_domain::{SealedCategory, SealedProduct, TcgGame};

        let db = PriceDexDb::open_in_memory().unwrap();
        db.upsert_sealed_product(&SealedProduct {
            id: "pkmn-sealed-209437".into(),
            game: TcgGame::Pokemon,
            set_id: None,
            name_fr: "Team Rocket Display Boosters [Unlimited Edition]".into(),
            name_en: "Team Rocket Booster Box [Unlimited Edition]".into(),
            category: SealedCategory::BoosterBox,
            ean_barcode: None,
            language: CardLanguage::Fr,
            msrp_eur_cents: Some(9_200_000),
        })
        .unwrap();
        let feed = PriceFeed {
            version: 1,
            generated_at: Utc::now(),
            source: "test".into(),
            language: None,
            accuracy: None,
            entries: vec![PriceFeedEntry {
                catalog_id: "pkmn-sealed-209437".into(),
                cm_trend: Some(878_000),
                cm_low: Some(2_699_090),
                cm_product_id: Some(271_999),
                cm_name: Some("Team Rocket Booster Box".into()),
                tcgplayer_id: Some(209_437),
                ..Default::default()
            }],
        };
        let stats = db.apply_price_feed(&feed).unwrap();
        assert_eq!(stats.cards_updated, 1);

        let quote = db
            .latest_price_quote(
                ItemKind::Sealed,
                "pkmn-sealed-209437",
                CardLanguage::Fr,
                CardFinish::Normal,
                None,
            )
            .unwrap()
            .unwrap();
        assert_eq!(quote.price_cents, 878_000);
        let refs = db.market_refs("pkmn-sealed-209437").unwrap();
        assert_eq!(refs.cardmarket_name.as_deref(), Some("Team Rocket Booster Box"));
        assert_eq!(refs.tcgplayer_product_id, Some(209_437));
    }

}
