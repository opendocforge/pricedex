use std::collections::HashMap;

use chrono::{Duration, Utc};
use pricedex_db::{DbError, PriceDexDb};
use pricedex_domain::{
    format_graded_key, graded_value_multiplier, AlertDirection, CardLanguage, CollectionEntry,
    Currency, GradingCompany, ItemKind, PriceAlert, PriceQuote,
};
use serde::{Deserialize, Serialize};
use thiserror::Error;

#[derive(Debug, Error)]
pub enum PricingError {
    #[error("database error: {0}")]
    Db(#[from] DbError),
}

/// Offline-capable FX table (relative to EUR) that can be refreshed from the backend.
#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct FxRates {
    /// Units of currency per 1.00 EUR.
    rates_per_eur: HashMap<Currency, f64>,
}

impl Default for FxRates {
    fn default() -> Self {
        let mut rates_per_eur = HashMap::new();
        rates_per_eur.insert(Currency::Eur, 1.0);
        rates_per_eur.insert(Currency::Usd, 1.08);
        rates_per_eur.insert(Currency::Jpy, 162.0);
        rates_per_eur.insert(Currency::Gbp, 0.85);
        rates_per_eur.insert(Currency::Chf, 0.94);
        rates_per_eur.insert(Currency::Cad, 1.50);
        Self { rates_per_eur }
    }
}

impl FxRates {
    pub fn convert_minor(&self, amount_minor: i64, from: Currency, to: Currency) -> i64 {
        if from == to {
            return amount_minor;
        }
        let from_major = to_major(amount_minor, from);
        let rate_from = self.rates_per_eur.get(&from).copied().unwrap_or(1.0);
        let rate_to = self.rates_per_eur.get(&to).copied().unwrap_or(1.0);
        let in_eur = from_major / rate_from;
        let in_target = in_eur * rate_to;
        from_major_to_minor(in_target, to)
    }
}

fn to_major(minor: i64, currency: Currency) -> f64 {
    match currency {
        Currency::Jpy => minor as f64,
        _ => minor as f64 / 100.0,
    }
}

fn from_major_to_minor(major: f64, currency: Currency) -> i64 {
    match currency {
        Currency::Jpy => major.round() as i64,
        _ => (major * 100.0).round() as i64,
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum LiquidityTier {
    /// High turnover (40+ sales / 30d): sells in hours/days near market price.
    High,
    /// Medium turnover (12-39 sales / 30d): sells in 1-2 weeks.
    Medium,
    /// Low turnover (3-11 sales / 30d): niche/collector demand.
    Low,
    /// Illiquid (1-2 sales / 30d): price is indicative only.
    Illiquid,
    /// No sales volume known: the price sources (Cardmarket and TCGplayer price guides)
    /// do not publish one, so the turnover is not shown rather than guessed.
    Unknown,
}

impl LiquidityTier {
    /// `sales_30d == 0` means "no volume reported", not "no sale": the daily price feed
    /// always stores 0.
    pub fn from_sales_30d(sales_30d: u32) -> Self {
        match sales_30d {
            40.. => Self::High,
            12..=39 => Self::Medium,
            3..=11 => Self::Low,
            1..=2 => Self::Illiquid,
            0 => Self::Unknown,
        }
    }

    pub fn score_0_to_100(sales_30d: u32) -> u8 {
        ((sales_30d as f64 / 60.0).min(1.0) * 100.0).round() as u8
    }
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct ValuedEntry {
    pub entry_id: String,
    pub catalog_id: String,
    pub item_kind: ItemKind,
    pub language: CardLanguage,
    pub quantity: u32,
    pub unit_market_value_cents: i64,
    pub total_market_value_cents: i64,
    pub cost_basis_cents: Option<i64>,
    pub unrealized_pnl_cents: Option<i64>,
    pub liquidity_tier: LiquidityTier,
    pub liquidity_score: u8,
    pub currency: Currency,
    /// Date d'ajout à la collection (secondes Unix) : sert au tri « Ajout récent ».
    pub added_at_unix: i64,
    /// Note d'une carte gradée (« PSA 10 ») ; `None` pour une carte brute ou un scellé.
    pub graded_label: Option<String>,
    /// Valeur tirée de la cote d'une version à part (reverse, 1re édition…) : la variation relevée
    /// pour la carte ne s'y applique pas.
    pub other_version: bool,
}

/// Point de la courbe de la collection, en euros.
#[derive(Debug, Clone, PartialEq)]
pub struct PortfolioHistoryPoint {
    pub date_label: String,
    /// Jours écoulés depuis le 1er janvier 1970.
    pub epoch_day: i64,
    pub market_value_cents: i64,
    pub invested_cents: i64,
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct PortfolioSummary {
    pub currency: Currency,
    pub total_items: u32,
    pub unique_entries: u32,
    pub total_market_value_cents: i64,
    pub total_cost_basis_cents: i64,
    pub unrealized_pnl_cents: i64,
    pub roi_percent: f32,
    pub singles_value_cents: i64,
    pub graded_value_cents: i64,
    pub sealed_value_cents: i64,
    pub average_liquidity_score: u8,
    pub entries: Vec<ValuedEntry>,
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct GradingRoiEstimate {
    pub company: GradingCompany,
    pub raw_value_cents: i64,
    pub grading_fee_cents: i64,
    pub estimated_grade_10_value_cents: i64,
    pub estimated_grade_9_value_cents: i64,
    pub net_profit_if_10_cents: i64,
    pub net_profit_if_9_cents: i64,
    pub expected_value_cents: i64,
    pub recommended: bool,
    pub verdict: String,
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct TriggeredAlert {
    pub alert: PriceAlert,
    pub current_price_cents: i64,
    pub currency: Currency,
    /// La cote du jour est une estimation (tendance Cardmarket aberrante).
    pub is_estimate: bool,
}

/// Cote de marché d'un exemplaire et coefficient à lui appliquer.
///
/// Un exemplaire sans cote dans sa langue ou pour sa note ne vaut pas 0 : la fiche de la carte
/// affiche bien un prix. On reprend la même cote que la fiche (langue de repli, puis cote brute
/// avec le coefficient de la note pour une carte gradée).
pub fn market_quote_for_entry(
    db: &PriceDexDb,
    entry: &CollectionEntry,
) -> Result<Option<(PriceQuote, f64)>, PricingError> {
    let langs = pricedex_domain::valuation_languages(entry.language);

    if let Some(graded) = entry.graded.as_ref() {
        let key = format_graded_key(graded);
        for lang in &langs {
            if let Some(q) = db.latest_price_quote(
                entry.item_kind,
                &entry.catalog_id,
                *lang,
                entry.finish,
                Some(&key),
            )? {
                return Ok(Some((q, 1.0)));
            }
        }
    }

    // L'état ne s'applique qu'aux cartes non gradées ; une carte gradée prend le coefficient de sa note.
    let multiplier = match (&entry.graded, entry.item_kind) {
        (Some(graded), ItemKind::Card) => graded_value_multiplier(graded.company, graded.grade),
        (None, ItemKind::Card) => entry.condition.price_multiplier(),
        _ => 1.0,
    };
    for lang in &langs {
        if let Some(q) = db.latest_price_quote(
            entry.item_kind,
            &entry.catalog_id,
            *lang,
            entry.finish,
            None,
        )? {
            return Ok(Some((q, multiplier)));
        }
    }
    Ok(None)
}

/// Computes market value of a single `CollectionEntry` in `target_currency`.
pub fn value_entry(
    db: &PriceDexDb,
    entry: &CollectionEntry,
    target_currency: Currency,
    fx: &FxRates,
) -> Result<ValuedEntry, PricingError> {
    let quote = market_quote_for_entry(db, entry)?;
    value_with_quote(db, entry, quote.as_ref(), target_currency, fx)
}

fn value_with_quote(
    db: &PriceDexDb,
    entry: &CollectionEntry,
    quote: Option<&(PriceQuote, f64)>,
    target_currency: Currency,
    fx: &FxRates,
) -> Result<ValuedEntry, PricingError> {
    let other_version = match quote {
        Some((q, _)) if entry.item_kind == ItemKind::Card => db.is_version_quote(q)?,
        _ => false,
    };
    let (unit_market_value_cents, sales_30d) = match quote {
        Some((q, multiplier)) => {
            let base_in_target = fx.convert_minor(q.price_cents, q.currency, target_currency);
            let adjusted = if *multiplier == 1.0 {
                base_in_target
            } else {
                (base_in_target as f64 * multiplier).round() as i64
            };
            (adjusted, q.sales_30d)
        }
        None if entry.item_kind == ItemKind::Sealed => {
            let fallback_eur = db
                .get_sealed_product(&entry.catalog_id)?
                .and_then(|s| s.catalog_value_cents())
                .unwrap_or(0);
            if fallback_eur > 0 {
                // Valeur figée du catalogue : aucun volume de ventes connu.
                (
                    fx.convert_minor(fallback_eur, Currency::Eur, target_currency),
                    0,
                )
            } else {
                (0, 0)
            }
        }
        None => (0, 0),
    };

    let total_market_value_cents = unit_market_value_cents * entry.quantity as i64;
    let cost_basis_cents = entry.purchase_price_cents.map(|unit_cost| {
        fx.convert_minor(unit_cost, entry.purchase_currency, target_currency)
            * entry.quantity as i64
    });
    let unrealized_pnl_cents = cost_basis_cents.map(|cost| total_market_value_cents - cost);

    Ok(ValuedEntry {
        entry_id: entry.id.clone(),
        catalog_id: entry.catalog_id.clone(),
        item_kind: entry.item_kind,
        language: entry.language,
        quantity: entry.quantity,
        unit_market_value_cents,
        total_market_value_cents,
        cost_basis_cents,
        unrealized_pnl_cents,
        liquidity_tier: LiquidityTier::from_sales_30d(sales_30d),
        liquidity_score: LiquidityTier::score_0_to_100(sales_30d),
        currency: target_currency,
        added_at_unix: entry.created_at.timestamp(),
        graded_label: entry
            .graded
            .as_ref()
            .map(|g| format!("{} {}", g.company.as_str(), g.grade)),
        other_version,
    })
}

/// Courbe de la collection sur `days` jours, en euros. Son dernier point est la valeur affichée :
/// mêmes cotes, mêmes coefficients, mêmes devises. Avant son premier relevé, un article garde celui-ci ;
/// une version sans historique (reverse, 1re édition…) garde sa cote du jour.
pub fn portfolio_history(
    db: &PriceDexDb,
    days: u32,
    fx: &FxRates,
) -> Result<Vec<PortfolioHistoryPoint>, PricingError> {
    let days_ago: [i64; 8] = match days {
        0..=7 => [7, 6, 5, 4, 3, 2, 1, 0],
        8..=30 => [30, 25, 20, 15, 10, 7, 3, 0],
        31..=90 => [90, 75, 60, 45, 30, 15, 7, 0],
        _ => [365, 300, 240, 180, 120, 60, 30, 0],
    };
    let now = Utc::now();
    let mut points: Vec<PortfolioHistoryPoint> = Vec::with_capacity(days_ago.len());
    let cutoffs = days_ago.map(|d| now - Duration::days(d));
    for cutoff in &cutoffs {
        points.push(PortfolioHistoryPoint {
            date_label: cutoff.format("%d/%m").to_string(),
            epoch_day: cutoff.timestamp().div_euclid(86_400),
            market_value_cents: 0,
            invested_cents: 0,
        });
    }
    for entry in db.list_collection_entries(None)? {
        let quote = market_quote_for_entry(db, &entry)?;
        let valued = value_with_quote(db, &entry, quote.as_ref(), Currency::Eur, fx)?;
        let past = match &quote {
            Some((q, _)) => db.quote_points(q)?,
            None => Vec::new(),
        };
        let multiplier = quote.as_ref().map_or(1.0, |(_, m)| *m);
        for (point, cutoff) in points.iter_mut().zip(&cutoffs) {
            let known = past.iter().rev().find(|q| q.recorded_at <= *cutoff).or(past.first());
            let unit = known.map_or(valued.unit_market_value_cents, |q| {
                (fx.convert_minor(q.price_cents, q.currency, Currency::Eur) as f64 * multiplier).round() as i64
            });
            point.market_value_cents += unit * i64::from(entry.quantity);
            point.invested_cents += valued.cost_basis_cents.unwrap_or(0);
        }
    }
    Ok(points)
}

/// Computes the complete Portfolio valuation (stock-like dashboard with P&L, split & liquidity).
pub fn compute_portfolio(
    db: &PriceDexDb,
    binder_id: Option<&str>,
    target_currency: Currency,
    fx: &FxRates,
) -> Result<PortfolioSummary, PricingError> {
    let entries = db.list_collection_entries(binder_id)?;
    let mut valued = Vec::with_capacity(entries.len());

    let mut total_items = 0u32;
    let mut total_market_value_cents = 0i64;
    let mut total_cost_basis_cents = 0i64;
    let mut singles_value_cents = 0i64;
    let mut graded_value_cents = 0i64;
    let mut sealed_value_cents = 0i64;
    let mut liquidity_weighted_sum = 0f64;
    let mut liquidity_weight = 0f64;

    for entry in &entries {
        let v = value_entry(db, entry, target_currency, fx)?;
        total_items += entry.quantity;
        total_market_value_cents += v.total_market_value_cents;
        if let Some(cost) = v.cost_basis_cents {
            total_cost_basis_cents += cost;
        }
        match (entry.item_kind, entry.graded.is_some()) {
            (ItemKind::Sealed, _) => sealed_value_cents += v.total_market_value_cents,
            (ItemKind::Card, true) => graded_value_cents += v.total_market_value_cents,
            (ItemKind::Card, false) => singles_value_cents += v.total_market_value_cents,
        }
        // Seules les lignes dont le volume de ventes est connu entrent dans la moyenne.
        if v.liquidity_tier != LiquidityTier::Unknown {
            let weight = v.total_market_value_cents.max(1) as f64;
            liquidity_weighted_sum += v.liquidity_score as f64 * weight;
            liquidity_weight += weight;
        }
        valued.push(v);
    }

    let unrealized_pnl_cents = total_market_value_cents - total_cost_basis_cents;
    let roi_percent = if total_cost_basis_cents > 0 {
        (unrealized_pnl_cents as f32 / total_cost_basis_cents as f32) * 100.0
    } else {
        0.0
    };

    // 0 quand aucune ligne n'a de volume connu : les apps masquent alors l'indicateur.
    let average_liquidity_score = if liquidity_weight > 0.0 {
        (liquidity_weighted_sum / liquidity_weight).round() as u8
    } else {
        0
    };

    Ok(PortfolioSummary {
        currency: target_currency,
        total_items,
        unique_entries: entries.len() as u32,
        total_market_value_cents,
        total_cost_basis_cents,
        unrealized_pnl_cents,
        roi_percent,
        singles_value_cents,
        graded_value_cents,
        sealed_value_cents,
        average_liquidity_score,
        entries: valued,
    })
}

/// Evaluates whether sending a raw card to a grading company is financially worthwhile
/// given the estimated probability (0.0..=1.0) of achieving a Grade 10 from pre-grading.
pub fn estimate_grading_roi(
    db: &PriceDexDb,
    catalog_id: &str,
    language: CardLanguage,
    company: GradingCompany,
    prob_grade_10: f32,
    fx: &FxRates,
) -> Result<GradingRoiEstimate, PricingError> {
    let prob_10 = prob_grade_10.clamp(0.0, 1.0);
    let prob_9 = 1.0 - prob_10;

    // Les cotes sont enregistrées sur la finition par défaut de la carte (normale, holo,
    // full art…) : chercher une autre finition ne trouverait aucune cote.
    let finish = db
        .get_card(catalog_id)?
        .map(|card| card.default_finish)
        .unwrap_or(pricedex_domain::CardFinish::Normal);

    let raw_quote = db.latest_shown_quote(ItemKind::Card, catalog_id, language, finish)?;
    let raw_value_cents = raw_quote
        .as_ref()
        .map(|q| fx.convert_minor(q.price_cents, q.currency, Currency::Eur))
        .unwrap_or(0);

    let key_10 = format!("{}:10.0", company.as_str());
    let key_9 = format!("{}:9.0", company.as_str());

    let grade_10_cents = db
        .latest_price_quote(
            ItemKind::Card,
            catalog_id,
            language,
            finish,
            Some(&key_10),
        )?
        .map(|q| fx.convert_minor(q.price_cents, q.currency, Currency::Eur))
        .unwrap_or_else(|| (raw_value_cents as f64 * 2.3).round() as i64);

    let grade_9_cents = db
        .latest_price_quote(
            ItemKind::Card,
            catalog_id,
            language,
            finish,
            Some(&key_9),
        )?
        .map(|q| fx.convert_minor(q.price_cents, q.currency, Currency::Eur))
        .unwrap_or_else(|| (raw_value_cents as f64 * 1.1).round() as i64);

    let grading_fee_cents = company.typical_fee_eur_cents();
    let net_profit_if_10_cents = grade_10_cents - raw_value_cents - grading_fee_cents;
    let net_profit_if_9_cents = grade_9_cents - raw_value_cents - grading_fee_cents;

    let expected_gross =
        (grade_10_cents as f64 * prob_10 as f64) + (grade_9_cents as f64 * prob_9 as f64);
    let expected_value_cents = expected_gross.round() as i64 - raw_value_cents - grading_fee_cents;
    // > +15.00 EUR expected upside, et une cote pour le dire.
    let recommended = raw_value_cents > 0 && expected_value_cents > 1500;

    let verdict = if raw_value_cents <= 0 {
        "Carte sans cote : impossible de dire si la gradation serait rentable.".into()
    } else if recommended {
        format!(
            "Rentable : espérance nette +{:.2} € chez {} (prob. 10 : {:.0}%)",
            expected_value_cents as f64 / 100.0,
            company.as_str(),
            prob_10 * 100.0
        )
    } else if net_profit_if_10_cents > 0 {
        format!(
            "Risqué : rentable uniquement en {} 10 (+{:.2} €), perte probable en 9 ({:.2} €)",
            company.as_str(),
            net_profit_if_10_cents as f64 / 100.0,
            net_profit_if_9_cents as f64 / 100.0
        )
    } else {
        "Non rentable financièrement : mieux vaut conserver ou vendre la carte raw.".into()
    };

    Ok(GradingRoiEstimate {
        company,
        raw_value_cents,
        grading_fee_cents,
        estimated_grade_10_value_cents: grade_10_cents,
        estimated_grade_9_value_cents: grade_9_cents,
        net_profit_if_10_cents,
        net_profit_if_9_cents,
        expected_value_cents,
        recommended,
        verdict,
    })
}

/// Checks all active alerts against the latest market quotes.
pub fn evaluate_price_alerts(
    db: &PriceDexDb,
    fx: &FxRates,
) -> Result<Vec<TriggeredAlert>, PricingError> {
    let alerts = db.list_active_alerts()?;
    let mut triggered = Vec::new();

    for alert in alerts {
        // La cote affichée sur la fiche, celle qui a servi à fixer le seuil.
        if let Some(quote) = db.latest_shown_quote(
            alert.item_kind,
            &alert.catalog_id,
            alert.language,
            db.get_card(&alert.catalog_id)?
                .map(|c| c.default_finish)
                .unwrap_or(pricedex_domain::CardFinish::Normal),
        )? {
            let current = fx.convert_minor(quote.price_cents, quote.currency, alert.currency);
            let hit = match alert.direction {
                AlertDirection::Above => current >= alert.threshold_cents,
                AlertDirection::Below => current <= alert.threshold_cents,
            };
            if hit {
                triggered.push(TriggeredAlert {
                    currency: alert.currency,
                    alert,
                    current_price_cents: current,
                    is_estimate: quote.source == pricedex_domain::PriceSource::CardmarketEstimate,
                });
            }
        }
    }

    Ok(triggered)
}

/// Alertes à signaler maintenant : une seule fois par franchissement du seuil. L'alerte se réarme
/// quand le prix repasse de l'autre côté. Une cote estimée ne compte pas : l'alerte attend un vrai
/// relevé.
pub fn take_new_alerts(db: &PriceDexDb, fx: &FxRates) -> Result<Vec<TriggeredAlert>, PricingError> {
    let hits = evaluate_price_alerts(db, fx)?;
    let mut fresh = Vec::new();
    for alert in db.list_active_alerts()? {
        match hits.iter().find(|h| h.alert.id == alert.id) {
            Some(hit) if !hit.is_estimate => {
                if db.set_alert_notified(&alert.id, true)? {
                    fresh.push(hit.clone());
                }
            }
            Some(_) => {}
            None => {
                db.set_alert_notified(&alert.id, false)?;
            }
        }
    }
    Ok(fresh)
}

#[cfg(test)]
mod tests {
    use super::*;
    use chrono::Utc;
    use pricedex_db::seed::seed_pokemon_starter_catalog;
    use pricedex_domain::{CardCondition, CardFinish, GradedInfo};

    #[test]
    fn portfolio_calculates_pnl_splits_and_liquidity() {
        let db = PriceDexDb::open_in_memory().unwrap();
        seed_pokemon_starter_catalog(&db).unwrap();
        let now = Utc::now();

        // Add 1 raw Dracaufeu ex FR (market 198€, bought 150€)
        db.upsert_collection_entry(&CollectionEntry {
            id: "c1".into(),
            binder_id: None,
            item_kind: ItemKind::Card,
            catalog_id: "pkmn-sv3pt5-199".into(),
            language: CardLanguage::Fr,
            finish: CardFinish::AltArt,
            condition: CardCondition::NM,
            graded: None,
            quantity: 1,
            purchase_price_cents: Some(15000),
            purchase_currency: Currency::Eur,
            acquired_at: None,
            notes: None,
            created_at: now,
            updated_at: now,
        })
        .unwrap();

        // Add 1 PSA 10 Dracaufeu ex FR (market 495€, bought 400€)
        db.upsert_collection_entry(&CollectionEntry {
            id: "c2".into(),
            binder_id: None,
            item_kind: ItemKind::Card,
            catalog_id: "pkmn-sv3pt5-199".into(),
            language: CardLanguage::Fr,
            finish: CardFinish::AltArt,
            condition: CardCondition::MT,
            graded: Some(GradedInfo {
                company: GradingCompany::Psa,
                grade: 10.0,
                cert_number: Some("91234567".into()),
            }),
            quantity: 1,
            purchase_price_cents: Some(40000),
            purchase_currency: Currency::Eur,
            acquired_at: None,
            notes: None,
            created_at: now,
            updated_at: now,
        })
        .unwrap();

        // Add 2 ETB 151 FR (market 132€ each, bought 60€ each)
        db.upsert_collection_entry(&CollectionEntry {
            id: "s1".into(),
            binder_id: None,
            item_kind: ItemKind::Sealed,
            catalog_id: "sealed-sv3pt5-etb-fr".into(),
            language: CardLanguage::Fr,
            finish: CardFinish::Normal,
            condition: CardCondition::NM,
            graded: None,
            quantity: 2,
            purchase_price_cents: Some(6000),
            purchase_currency: Currency::Eur,
            acquired_at: None,
            notes: None,
            created_at: now,
            updated_at: now,
        })
        .unwrap();

        let fx = FxRates::default();
        let summary = compute_portfolio(&db, None, Currency::Eur, &fx).unwrap();

        assert_eq!(summary.total_items, 4);
        assert_eq!(summary.singles_value_cents, 19800);
        assert_eq!(summary.graded_value_cents, 49500);
        assert_eq!(summary.sealed_value_cents, 26400);
        assert_eq!(summary.total_market_value_cents, 95700);
        assert_eq!(summary.total_cost_basis_cents, 67000);
        assert_eq!(summary.unrealized_pnl_cents, 28700);
        assert!(summary.average_liquidity_score > 40);
    }

    #[test]
    fn grading_roi_recommends_only_when_expected_value_is_positive() {
        let db = PriceDexDb::open_in_memory().unwrap();
        seed_pokemon_starter_catalog(&db).unwrap();
        let fx = FxRates::default();

        let good = estimate_grading_roi(
            &db,
            "pkmn-sv3pt5-199",
            CardLanguage::Fr,
            GradingCompany::Psa,
            0.75,
            &fx,
        )
        .unwrap();
        assert!(good.recommended);
        assert!(good.expected_value_cents > 15000);

        let risky = estimate_grading_roi(
            &db,
            "pkmn-sv3pt5-199",
            CardLanguage::Fr,
            GradingCompany::Psa,
            0.05,
            &fx,
        )
        .unwrap();
        assert!(!risky.recommended);
    }

    #[test]
    fn unknown_sales_volume_is_not_shown_as_liquidity() {
        use pricedex_db::feed::{PriceFeed, PriceFeedEntry};

        let db = PriceDexDb::open_in_memory().unwrap();
        seed_pokemon_starter_catalog(&db).unwrap();
        // Le flux quotidien ne connaît pas le volume de ventes (sales_30d = 0).
        db.apply_price_feed(&PriceFeed {
            version: 1,
            generated_at: Utc::now(),
            source: "test".into(),
            language: None,
            accuracy: None,
            entries: vec![PriceFeedEntry {
                catalog_id: "pkmn-base1-4".into(),
                cm_trend: Some(30_000),
                ..Default::default()
            }],
        })
        .unwrap();
        let now = Utc::now();
        db.upsert_collection_entry(&CollectionEntry {
            id: "feed-only".into(),
            binder_id: None,
            item_kind: ItemKind::Card,
            catalog_id: "pkmn-base1-4".into(),
            language: CardLanguage::Fr,
            finish: CardFinish::Holo,
            condition: CardCondition::NM,
            graded: None,
            quantity: 1,
            purchase_price_cents: None,
            purchase_currency: Currency::Eur,
            acquired_at: None,
            notes: None,
            created_at: now,
            updated_at: now,
        })
        .unwrap();

        let summary = compute_portfolio(&db, None, Currency::Eur, &FxRates::default()).unwrap();
        assert!(summary.total_market_value_cents > 0);
        assert_eq!(summary.entries[0].liquidity_tier, LiquidityTier::Unknown);
        assert_eq!(summary.average_liquidity_score, 0);
    }

    #[test]
    fn grading_roi_uses_the_card_default_finish() {
        use pricedex_db::feed::{PriceFeed, PriceFeedEntry};
        use pricedex_domain::PriceQuote;

        let db = PriceDexDb::open_in_memory().unwrap();
        seed_pokemon_starter_catalog(&db).unwrap();
        // Une cote isolée sur une autre finition (ici alt art) ne doit pas servir de base
        // au calcul pour le Dracaufeu de base, dont la finition par défaut est holo.
        db.insert_price_quote(&PriceQuote {
            item_kind: ItemKind::Card,
            catalog_id: "pkmn-base1-4".into(),
            language: CardLanguage::Fr,
            finish: CardFinish::AltArt,
            graded_key: None,
            source: pricedex_domain::PriceSource::CardmarketTrend,
            price_cents: 250_000,
            currency: Currency::Eur,
            sales_30d: 0,
            recorded_at: Utc::now() - chrono::Duration::days(3),
        })
        .unwrap();
        // Le flux quotidien cote la carte sur sa finition par défaut.
        db.apply_price_feed(&PriceFeed {
            version: 1,
            generated_at: Utc::now(),
            source: "test".into(),
            language: None,
            accuracy: None,
            entries: vec![PriceFeedEntry {
                catalog_id: "pkmn-base1-4".into(),
                cm_trend: Some(30_000),
                ..Default::default()
            }],
        })
        .unwrap();

        let estimate = estimate_grading_roi(
            &db,
            "pkmn-base1-4",
            CardLanguage::Fr,
            GradingCompany::Psa,
            0.5,
            &FxRates::default(),
        )
        .unwrap();
        assert_eq!(estimate.raw_value_cents, 30_000, "{estimate:?}");
    }

    #[test]
    fn entries_without_own_quote_use_the_card_page_price() {
        use pricedex_db::feed::{PriceFeed, PriceFeedEntry};

        let db = PriceDexDb::open_in_memory().unwrap();
        seed_pokemon_starter_catalog(&db).unwrap();
        // Le flux ne cote la carte qu'en français (Cardmarket), comme sur la fiche.
        db.apply_price_feed(&PriceFeed {
            version: 1,
            generated_at: Utc::now(),
            source: "test".into(),
            language: None,
            accuracy: None,
            entries: vec![PriceFeedEntry {
                catalog_id: "pkmn-base1-4".into(),
                cm_trend: Some(30_000),
                ..Default::default()
            }],
        })
        .unwrap();
        let now = Utc::now();
        let entry =
            |id: &str, language: CardLanguage, graded: Option<GradedInfo>| CollectionEntry {
                id: id.into(),
                binder_id: None,
                item_kind: ItemKind::Card,
                catalog_id: "pkmn-base1-4".into(),
                language,
                finish: CardFinish::Holo,
                condition: CardCondition::NM,
                graded,
                quantity: 1,
                purchase_price_cents: Some(10_000),
                purchase_currency: Currency::Eur,
                acquired_at: None,
                notes: None,
                created_at: now,
                updated_at: now,
            };
        // Un exemplaire japonais, sans cote japonaise : il prend la cote de la fiche.
        db.upsert_collection_entry(&entry("jp", CardLanguage::Jp, None))
            .unwrap();
        // Un PSA 9 sans cote gradée : cote brute × coefficient PSA 9.
        db.upsert_collection_entry(&entry(
            "psa9",
            CardLanguage::Fr,
            Some(GradedInfo {
                company: GradingCompany::Psa,
                grade: 9.0,
                cert_number: None,
            }),
        ))
        .unwrap();

        let fx = FxRates::default();
        let summary = compute_portfolio(&db, None, Currency::Eur, &fx).unwrap();
        let value_of = |id: &str| {
            summary
                .entries
                .iter()
                .find(|e| e.entry_id == id)
                .map(|e| e.total_market_value_cents)
        };
        assert_eq!(value_of("jp"), Some(30_000));
        assert_eq!(value_of("psa9"), Some(52_500));
        assert_eq!(summary.total_market_value_cents, 82_500);

        // La courbe du portefeuille compte aussi ces exemplaires.
        let history = portfolio_history(&db, 7, &FxRates::default()).unwrap();
        assert_eq!(history.last().map(|p| p.market_value_cents), Some(82_500));
    }

    #[test]
    fn english_copies_are_valued_at_the_cardmarket_price() {
        use pricedex_db::feed::{PriceFeed, PriceFeedEntry};

        let db = PriceDexDb::open_in_memory().unwrap();
        seed_pokemon_starter_catalog(&db).unwrap();
        // Cardmarket 100 € et TCGplayer 216 $ (= 200 €) : deux marchés qui divergent souvent.
        db.apply_price_feed(&PriceFeed {
            version: 1,
            generated_at: Utc::now(),
            source: "test".into(),
            language: None,
            accuracy: None,
            entries: vec![PriceFeedEntry {
                catalog_id: "pkmn-base1-4".into(),
                cm_trend: Some(10_000),
                tp_market_usd: Some(21_600),
                ..Default::default()
            }],
        })
        .unwrap();
        let now = Utc::now();
        let entry = CollectionEntry {
            id: "en".into(),
            binder_id: None,
            item_kind: ItemKind::Card,
            catalog_id: "pkmn-base1-4".into(),
            language: CardLanguage::En,
            finish: CardFinish::Holo,
            condition: CardCondition::NM,
            graded: None,
            quantity: 1,
            purchase_price_cents: None,
            purchase_currency: Currency::Eur,
            acquired_at: None,
            notes: None,
            created_at: now,
            updated_at: now,
        };
        db.upsert_collection_entry(&entry).unwrap();

        // Même prix que la fiche et que Cardmarket, quelle que soit la langue de l'exemplaire.
        let valued = value_entry(&db, &entry, Currency::Eur, &FxRates::default()).unwrap();
        assert_eq!(valued.unit_market_value_cents, 10_000);
        let history = portfolio_history(&db, 7, &FxRates::default()).unwrap();
        assert_eq!(history.last().map(|p| p.market_value_cents), Some(10_000));
    }

    fn feed(entries: Vec<pricedex_db::feed::PriceFeedEntry>) -> pricedex_db::feed::PriceFeed {
        pricedex_db::feed::PriceFeed { version: 1, generated_at: Utc::now(), source: "test".into(), language: None, accuracy: None, entries }
    }

    /// Carte sans cote Cardmarket : son prix américain sert partout où la fiche le montre.
    #[test]
    fn a_us_price_alone_feeds_alerts_grading_and_the_curve() {
        use pricedex_db::feed::PriceFeedEntry;

        let db = PriceDexDb::open_in_memory().unwrap();
        seed_pokemon_starter_catalog(&db).unwrap();
        let fx = FxRates::default();
        let known = db.get_card("pkmn-base1-4").unwrap().unwrap();
        let card = pricedex_domain::Card { id: "pkmn-base1-sans-cote".into(), number: "999/102".into(), ..known };
        db.upsert_card(&card).unwrap();
        let roi = |db: &PriceDexDb| {
            estimate_grading_roi(db, &card.id, CardLanguage::Fr, GradingCompany::Psa, 1.0, &fx).unwrap()
        };
        assert!(roi(&db).verdict.starts_with("Carte sans cote"));

        db.apply_price_feed(&feed(vec![PriceFeedEntry {
            catalog_id: card.id.clone(),
            tp_market_usd: Some(21_600),
            ..Default::default()
        }]))
        .unwrap();
        db.upsert_price_alert(&PriceAlert {
            id: "a".into(),
            item_kind: ItemKind::Card,
            catalog_id: card.id.clone(),
            language: CardLanguage::Fr,
            direction: AlertDirection::Below,
            threshold_cents: 25_000,
            currency: Currency::Eur,
            active: true,
            created_at: Utc::now(),
        })
        .unwrap();
        let hits = evaluate_price_alerts(&db, &fx).unwrap();
        assert_eq!(hits.iter().map(|h| h.current_price_cents).collect::<Vec<_>>(), [20_000]);
        assert_eq!(roi(&db).raw_value_cents, 20_000);

        let now = Utc::now();
        db.upsert_collection_entry(&CollectionEntry {
            id: "us".into(),
            binder_id: None,
            item_kind: ItemKind::Card,
            catalog_id: card.id.clone(),
            language: CardLanguage::En,
            finish: card.default_finish,
            condition: CardCondition::NM,
            graded: None,
            quantity: 2,
            purchase_price_cents: Some(10_800),
            purchase_currency: Currency::Usd,
            acquired_at: None,
            notes: None,
            created_at: now,
            updated_at: now,
        })
        .unwrap();
        // 216 $ font 200 €, et 108 $ payés font 100 €.
        let last = portfolio_history(&db, 7, &fx).unwrap().pop().unwrap();
        assert_eq!((last.market_value_cents, last.invested_cents), (40_000, 20_000));
    }

    /// Une 1re édition vaut sa propre cote, dans le total comme au bout de la courbe.
    #[test]
    fn the_curve_ends_at_the_value_of_the_version_owned() {
        use pricedex_db::feed::PriceFeedEntry;

        let db = PriceDexDb::open_in_memory().unwrap();
        seed_pokemon_starter_catalog(&db).unwrap();
        let fx = FxRates::default();
        db.apply_price_feed(&feed(vec![PriceFeedEntry {
            catalog_id: "pkmn-base1-4".into(),
            cm_trend: Some(30_000),
            versions: Some([("first_edition".to_string(), 108_000)].into()),
            ..Default::default()
        }]))
        .unwrap();
        let now = Utc::now();
        let copy = |id: &str, finish| CollectionEntry {
            id: id.into(),
            binder_id: None,
            item_kind: ItemKind::Card,
            catalog_id: "pkmn-base1-4".into(),
            language: CardLanguage::Fr,
            finish,
            condition: CardCondition::NM,
            graded: None,
            quantity: 1,
            purchase_price_cents: None,
            purchase_currency: Currency::Eur,
            acquired_at: None,
            notes: None,
            created_at: now,
            updated_at: now,
        };
        db.upsert_collection_entries(&[copy("1ed", CardFinish::FirstEdition), copy("holo", CardFinish::Holo)]).unwrap();

        let summary = compute_portfolio(&db, None, Currency::Eur, &fx).unwrap();
        assert_eq!(summary.total_market_value_cents, 130_000);
        assert_eq!(portfolio_history(&db, 30, &fx).unwrap().last().unwrap().market_value_cents, 130_000);
        let other = |id: &str| summary.entries.iter().find(|e| e.entry_id == id).unwrap().other_version;
        assert!(other("1ed") && !other("holo"));
    }

    #[test]
    fn an_alert_is_reported_once_per_crossing() {
        let db = PriceDexDb::open_in_memory().unwrap();
        seed_pokemon_starter_catalog(&db).unwrap();
        let fx = FxRates::default();
        let card = db.get_card("pkmn-sv3pt5-199").unwrap().unwrap();
        db.upsert_price_alert(&PriceAlert {
            id: "a".into(),
            item_kind: ItemKind::Card,
            catalog_id: card.id.clone(),
            language: CardLanguage::Fr,
            direction: AlertDirection::Below,
            threshold_cents: 10_000,
            currency: Currency::Eur,
            active: true,
            created_at: Utc::now(),
        })
        .unwrap();
        let mut minute = 0;
        let mut quote = |cents: i64, source: pricedex_domain::PriceSource| {
            minute += 1;
            db.insert_price_quote(&PriceQuote {
                item_kind: ItemKind::Card,
                catalog_id: card.id.clone(),
                language: CardLanguage::Fr,
                finish: card.default_finish,
                graded_key: None,
                source,
                price_cents: cents,
                currency: Currency::Eur,
                sales_30d: 0,
                recorded_at: Utc::now() + chrono::Duration::minutes(minute),
            })
            .unwrap();
            take_new_alerts(&db, &fx).unwrap().len()
        };
        assert_eq!(quote(12_000, pricedex_domain::PriceSource::CardmarketTrend), 0);
        assert_eq!(quote(9_000, pricedex_domain::PriceSource::CardmarketEstimate), 0, "estimation : on attend");
        assert_eq!(quote(9_500, pricedex_domain::PriceSource::CardmarketTrend), 1);
        assert_eq!(quote(9_000, pricedex_domain::PriceSource::CardmarketTrend), 0, "déjà signalée");
        assert_eq!(quote(11_000, pricedex_domain::PriceSource::CardmarketTrend), 0, "réarmée");
        assert_eq!(quote(9_900, pricedex_domain::PriceSource::CardmarketTrend), 1);
    }
}
