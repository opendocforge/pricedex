//! Données de marché partagées par le générateur du flux et l'app.
//!
//! - Historique quotidien des cotes (`history/<seau>.json` sur la branche `price-feed`) : la cote
//!   Cardmarket du jour (trend) et la moyenne des ventes réelles du jour (avg1), conservées jour
//!   après jour par GitHub Actions. Cardmarket ne publie que les prix du jour : sans cette
//!   accumulation, aucune courbe ne serait possible.
//! - Tendances du marché (`trends.json`) : plus fortes hausses et baisses par famille.
//! - Liens exacts vers Cardmarket et TCGplayer.

use std::collections::BTreeMap;

use chrono::{DateTime, Datelike, NaiveDate, Utc};
use pricedex_domain::{CardFinish, ItemKind, TcgGame};
use rusqlite::{params, OptionalExtension};
use serde::{Deserialize, Serialize};

use crate::{DbError, PriceDexDb};

pub const HISTORY_VERSION: u32 = 1;
pub const TRENDS_VERSION: u32 = 1;
/// Nombre de fichiers d'historique des scellés (un fichier par extension pour les cartes).
pub const SEALED_HISTORY_BUCKETS: u64 = 40;
/// Jours gardés au pas quotidien ; au-delà, un point par semaine.
pub const DAILY_RETENTION_DAYS: i64 = 120;
/// Profondeur maximale de l'historique.
pub const MAX_HISTORY_DAYS: i64 = 3 * 366;

// ---------------------------------------------------------------------------------------------
// Historique
// ---------------------------------------------------------------------------------------------

/// Historique d'un seau (une extension, ou un groupe de scellés).
#[derive(Debug, Clone, Default, Serialize, Deserialize, PartialEq)]
pub struct HistoryFile {
    pub v: u32,
    /// Jours relevés (AAAA-MM-JJ), du plus ancien au plus récent.
    pub days: Vec<String>,
    /// Séries par identifiant du catalogue, alignées sur `days`.
    pub items: BTreeMap<String, HistorySeries>,
}

/// Valeurs d'un produit, une par jour de [`HistoryFile::days`] (vide = pas de relevé ce jour-là).
#[derive(Debug, Clone, Default, Serialize, Deserialize, PartialEq)]
pub struct HistorySeries {
    /// Cote Cardmarket (trend), en centimes d'euro.
    #[serde(default, skip_serializing_if = "all_none")]
    pub t: Vec<Option<i64>>,
    /// Moyenne des ventes réelles du jour sur Cardmarket (avg1), en centimes d'euro.
    #[serde(default, skip_serializing_if = "all_none")]
    pub s: Vec<Option<i64>>,
    /// Prix des ventes sur TCGplayer (centimes de dollar). Dans `history/`, seulement pour un produit
    /// sans cote Cardmarket ; dans `us/`, un point par semaine depuis février 2024 pour tous.
    #[serde(default, skip_serializing_if = "all_none")]
    pub u: Vec<Option<i64>>,
}

impl HistorySeries {
    fn is_empty(&self) -> bool {
        all_none(&self.t) && all_none(&self.s) && all_none(&self.u)
    }
}

/// Un jour de l'historique d'un produit.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct HistoryPoint {
    pub day: NaiveDate,
    pub trend_cents: Option<i64>,
    pub sales_cents: Option<i64>,
    pub usd_cents: Option<i64>,
}

fn all_none(v: &[Option<i64>]) -> bool {
    v.iter().all(Option::is_none)
}

/// Relevé d'un jour pour un produit.
#[derive(Debug, Clone, PartialEq)]
pub struct DayValue {
    pub catalog_id: String,
    pub trend_cents: Option<i64>,
    pub sales_cents: Option<i64>,
    pub usd_cents: Option<i64>,
}

fn parse_day(s: &str) -> Option<NaiveDate> {
    NaiveDate::parse_from_str(s, "%Y-%m-%d").ok()
}

impl HistoryFile {
    pub fn new() -> Self {
        Self {
            v: HISTORY_VERSION,
            ..Default::default()
        }
    }

    /// Ajoute (ou remplace, si le jour est déjà le dernier relevé) les valeurs d'un jour.
    /// Les produits absents ce jour-là reçoivent une case vide.
    pub fn record_day(&mut self, day: NaiveDate, values: &[DayValue]) {
        let key = day.format("%Y-%m-%d").to_string();
        let idx = match self.days.last() {
            Some(last) if *last == key => self.days.len() - 1,
            Some(last) if parse_day(last).is_some_and(|d| d > day) => return,
            _ => {
                self.days.push(key);
                self.days.len() - 1
            }
        };
        let len = self.days.len();
        for series in self.items.values_mut() {
            series.t.resize(len, None);
            series.s.resize(len, None);
            series.u.resize(len, None);
            series.t[idx] = None;
            series.s[idx] = None;
            series.u[idx] = None;
        }
        for v in values {
            if v.trend_cents.is_none() && v.sales_cents.is_none() && v.usd_cents.is_none() {
                continue;
            }
            let series = self.items.entry(v.catalog_id.clone()).or_default();
            series.t.resize(len, None);
            series.s.resize(len, None);
            series.u.resize(len, None);
            series.t[idx] = v.trend_cents.filter(|c| *c > 0);
            series.s[idx] = v.sales_cents.filter(|c| *c > 0);
            series.u[idx] = v.usd_cents.filter(|c| *c > 0);
        }
        self.items.retain(|_, s| !s.is_empty());
    }

    /// Efface les cotes passées d'un produit qui n'ont pas le même ordre de grandeur que
    /// `reference` : relevés publiés avant la correction d'une tendance aberrante.
    pub fn drop_incoherent(&mut self, catalog_id: &str, reference: i64) {
        let Some(series) = self.items.get_mut(catalog_id) else { return };
        for (t, s) in series.t.iter_mut().zip(series.s.iter_mut()) {
            if t.is_some_and(|c| !coherent(c, Some(reference))) {
                *t = None;
                *s = None;
            }
        }
    }

    /// Allège l'historique : quotidien sur [`DAILY_RETENTION_DAYS`] jours, puis le dernier relevé
    /// de chaque semaine, jusqu'à [`MAX_HISTORY_DAYS`] jours.
    pub fn thin(&mut self, today: NaiveDate) {
        let parsed: Vec<Option<NaiveDate>> = self.days.iter().map(|d| parse_day(d)).collect();
        let mut keep = vec![false; parsed.len()];
        for (i, day) in parsed.iter().enumerate() {
            let Some(day) = day else { continue };
            let age = (today - *day).num_days();
            if age > MAX_HISTORY_DAYS {
                continue;
            }
            if age <= DAILY_RETENTION_DAYS {
                keep[i] = true;
                continue;
            }
            let week = day.iso_week();
            let next_same_week = parsed[i + 1..]
                .iter()
                .flatten()
                .next()
                .is_some_and(|n| n.iso_week() == week);
            keep[i] = !next_same_week;
        }
        let filter = |v: &mut Vec<Option<i64>>| {
            let mut i = 0;
            v.retain(|_| {
                let k = keep.get(i).copied().unwrap_or(false);
                i += 1;
                k
            });
        };
        let mut days_i = 0;
        self.days.retain(|_| {
            let k = keep[days_i];
            days_i += 1;
            k
        });
        for series in self.items.values_mut() {
            filter(&mut series.t);
            filter(&mut series.s);
            filter(&mut series.u);
        }
        self.items.retain(|_, s| !s.is_empty());
    }

    /// Jours relevés d'un produit, du plus ancien au plus récent.
    pub fn points(&self, catalog_id: &str) -> Vec<HistoryPoint> {
        let Some(series) = self.items.get(catalog_id) else {
            return Vec::new();
        };
        let at = |v: &[Option<i64>], i: usize| v.get(i).copied().flatten();
        self.days
            .iter()
            .enumerate()
            .filter_map(|(i, d)| {
                let p = HistoryPoint {
                    day: parse_day(d)?,
                    trend_cents: at(&series.t, i),
                    sales_cents: at(&series.s, i),
                    usd_cents: at(&series.u, i),
                };
                (p.trend_cents.is_some() || p.sales_cents.is_some() || p.usd_cents.is_some())
                    .then_some(p)
            })
            .collect()
    }
}

/// Seau d'historique d'un produit : l'extension pour une carte, un groupe pour un scellé.
pub fn history_bucket(item_kind: ItemKind, catalog_id: &str, set_id: Option<&str>) -> String {
    let raw = match (item_kind, set_id) {
        (ItemKind::Card, Some(set)) => set.to_string(),
        _ => {
            let n = catalog_id
                .rsplit('-')
                .next()
                .and_then(|tail| tail.parse::<u64>().ok())
                .unwrap_or_else(|| {
                    catalog_id
                        .bytes()
                        .fold(0u64, |h, b| h.wrapping_mul(31).wrapping_add(b as u64))
                });
            format!("sealed-{}", n % SEALED_HISTORY_BUCKETS)
        }
    };
    raw.chars()
        .map(|c| {
            if c.is_ascii_alphanumeric() || c == '-' || c == '.' || c == '_' {
                c
            } else {
                '_'
            }
        })
        .collect()
}

// ---------------------------------------------------------------------------------------------
// Tendances
// ---------------------------------------------------------------------------------------------

/// Familles de produits affichées dans l'onglet Tendances.
#[derive(Debug, Clone, Copy, Default, PartialEq, Eq, Hash, PartialOrd, Ord, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum TrendFamily {
    #[default]
    Cards,
    Etb,
    Displays,
    Sealed,
}

impl TrendFamily {
    pub fn as_str(&self) -> &'static str {
        match self {
            Self::Cards => "cards",
            Self::Etb => "etb",
            Self::Displays => "displays",
            Self::Sealed => "sealed",
        }
    }

    /// Prix minimal (centimes) pour figurer dans les tendances : sous ce seuil, quelques
    /// centimes d'écart font des pourcentages spectaculaires sans intérêt pour un investisseur.
    pub fn min_price_cents(&self) -> i64 {
        match self {
            Self::Cards => 500,
            Self::Etb | Self::Displays => 2_000,
            Self::Sealed => 1_000,
        }
    }
}

/// Sur quoi repose une variation.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
pub enum TrendBasis {
    /// Cote du jour comparée à la cote relevée il y a N jours.
    #[serde(rename = "h")]
    History,
    /// Moyenne des ventes sur 7 jours comparée à celle sur 30 jours (en attendant l'historique).
    #[serde(rename = "m")]
    Momentum,
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct TrendItem {
    #[serde(rename = "i")]
    pub catalog_id: String,
    pub from: i64,
    pub to: i64,
    pub pct: f32,
    #[serde(rename = "b")]
    pub basis: TrendBasis,
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct TrendGroup {
    pub family: TrendFamily,
    pub window_days: u32,
    pub risers: Vec<TrendItem>,
    pub fallers: Vec<TrendItem>,
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct TrendsFile {
    pub version: u32,
    pub generated_at: DateTime<Utc>,
    pub groups: Vec<TrendGroup>,
}

/// Données d'un produit pour le calcul des tendances.
#[derive(Debug, Clone, Default)]
pub struct TrendCandidate {
    pub catalog_id: String,
    pub family: TrendFamily,
    /// Points (jour, cote) du plus ancien au plus récent, aujourd'hui compris.
    pub history: Vec<(NaiveDate, i64)>,
    /// Moyenne des ventes du dernier jour.
    pub avg1: Option<i64>,
    pub avg7: Option<i64>,
    pub avg30: Option<i64>,
    /// Prix TCGplayer converti en euros, pour recouper la cote Cardmarket.
    pub other_market: Option<i64>,
    /// La cote du jour est une estimation (tendance Cardmarket aberrante) : hors tendances.
    pub estimated: bool,
}

/// Rapport maximal entre deux prix d'un même produit pour les juger cohérents.
const COHERENT_FACTOR: i64 = 3;

/// `true` si `other` est inconnu, ou du même ordre de grandeur que `value`.
fn coherent(value: i64, other: Option<i64>) -> bool {
    match other.filter(|o| *o > 0) {
        Some(o) => value.max(o) <= value.min(o).saturating_mul(COHERENT_FACTOR),
        None => true,
    }
}

/// Une moyenne 7 jours au-dessus de la moyenne 30 jours peut venir d'une seule vente atypique.
/// La variation n'est retenue que si la cote du jour et les ventes du dernier jour vont dans le
/// même sens, et si l'autre place de marché confirme l'ordre de grandeur.
fn momentum_confirmed(c: &TrendCandidate, from: i64, to: i64) -> bool {
    let same_side = |v: i64| if to > from { v > from } else { v < from };
    let (Some(avg1), Some((_, today))) = (c.avg1, c.history.last()) else { return false };
    same_side(avg1) && same_side(*today) && coherent(from, Some(to)) && coherent(to, c.other_market)
}

/// Cote d'il y a `window` jours : le dernier relevé fait au moins `window` jours avant le
/// dernier point, s'il n'est pas beaucoup plus ancien (trou dans les relevés).
fn value_window_ago(history: &[(NaiveDate, i64)], window: i64) -> Option<(i64, i64)> {
    let (last_day, last) = *history.last()?;
    let target = last_day - chrono::Duration::days(window);
    let slack = window / 2 + 2;
    history
        .iter()
        .rev()
        .find(|(d, _)| *d <= target)
        .filter(|(d, _)| (target - *d).num_days() <= slack)
        .map(|(_, v)| (*v, last))
}

/// Variation d'un produit sur `window` jours : l'historique réel s'il remonte assez loin, sinon
/// (cartes seulement, liste 7 jours) la moyenne des ventes 7 jours comparée à la moyenne 30 jours.
/// Les prix que les autres sources contredisent sont écartés.
pub fn trend_change(c: &TrendCandidate, window: i64) -> Option<TrendItem> {
    if c.estimated {
        return None;
    }
    let (from, to, basis) = match value_window_ago(&c.history, window) {
        Some((from, to)) if coherent(from, c.avg30) && coherent(to, c.avg30) => {
            (from, to, TrendBasis::History)
        }
        Some(_) => return None,
        None => match (c.avg30, c.avg7) {
            (Some(a30), Some(a7))
                if window == 7 && c.family == TrendFamily::Cards && momentum_confirmed(c, a30, a7) =>
            {
                (a30, a7, TrendBasis::Momentum)
            }
            _ => return None,
        },
    };
    let min = c.family.min_price_cents();
    if from <= 0 || to <= 0 || from.max(to) < min || from.min(to) < min / 3 {
        return None;
    }
    // Au moins 1 € d'écart : sous ce seuil, le bruit du marché domine.
    if (to - from).abs() < 100 {
        return None;
    }
    let pct = ((to - from) as f64 / from as f64 * 100.0) as f32;
    Some(TrendItem {
        catalog_id: c.catalog_id.clone(),
        from,
        to,
        pct,
        basis,
    })
}

/// Plus fortes hausses et baisses par famille, sur 7 et 30 jours.
pub fn compute_trends(
    candidates: &[TrendCandidate],
    generated_at: DateTime<Utc>,
    per_list: usize,
) -> TrendsFile {
    let mut groups = Vec::new();
    for family in [
        TrendFamily::Cards,
        TrendFamily::Etb,
        TrendFamily::Displays,
        TrendFamily::Sealed,
    ] {
        for window in [7u32, 30] {
            let mut changes: Vec<TrendItem> = candidates
                .iter()
                .filter(|c| c.family == family)
                .filter_map(|c| trend_change(c, window as i64))
                .collect();
            changes.sort_by(|a, b| b.pct.total_cmp(&a.pct));
            let risers: Vec<TrendItem> = changes
                .iter()
                .filter(|c| c.pct > 0.0)
                .take(per_list)
                .cloned()
                .collect();
            let fallers: Vec<TrendItem> = changes
                .iter()
                .rev()
                .filter(|c| c.pct < 0.0)
                .take(per_list)
                .cloned()
                .collect();
            groups.push(TrendGroup {
                family,
                window_days: window,
                risers,
                fallers,
            });
        }
    }
    TrendsFile {
        version: TRENDS_VERSION,
        generated_at,
        groups,
    }
}

// ---------------------------------------------------------------------------------------------
// Références et liens vers les places de marché
// ---------------------------------------------------------------------------------------------

/// Identifiants d'un produit chez les places de marché, venus du flux de prix.
#[derive(Debug, Clone, Default, PartialEq)]
pub struct MarketRefs {
    /// Fin de l'adresse de la carte sur Cardmarket : « Vivid-Voltage/Pikachu-VMAX-VIV44 ».
    pub cardmarket_path: Option<String>,
    pub cardmarket_product_id: Option<i64>,
    /// Nom exact du produit sur Cardmarket (en anglais, comme sur le site).
    pub cardmarket_name: Option<String>,
    pub tcgplayer_product_id: Option<i64>,
    /// Versions imprimées en plus de celle du catalogue ; `None` quand le flux ne les connaît pas.
    pub versions: Option<Vec<CardFinish>>,
}

/// Lien Cardmarket et indique s'il ouvre la fiche exacte (sinon une recherche).
#[derive(Debug, Clone, PartialEq)]
pub struct MarketLink {
    pub url: String,
    pub exact: bool,
}

fn url_encode(s: &str) -> String {
    let mut out = String::with_capacity(s.len() * 3);
    for b in s.bytes() {
        match b {
            b'A'..=b'Z' | b'a'..=b'z' | b'0'..=b'9' | b'-' | b'_' | b'.' | b'~' => {
                out.push(b as char)
            }
            b' ' => out.push_str("%20"),
            _ => out.push_str(&format!("%{b:02X}")),
        }
    }
    out
}

fn cardmarket_game_segment(game: TcgGame) -> &'static str {
    match game {
        TcgGame::Pokemon => "Pokemon",
        TcgGame::OnePiece => "OnePiece",
        TcgGame::Lorcana => "Lorcana",
        TcgGame::YuGiOh => "YuGiOh",
        TcgGame::Magic => "Magic",
        TcgGame::Riftbound => "Riftbound",
        TcgGame::FleshAndBlood => "FleshAndBlood",
    }
}

/// Lien Cardmarket : la fiche exacte quand on la connaît, sinon une recherche sur le nom anglais
/// exact (Cardmarket nomme ses produits en anglais : un nom français ne trouve rien).
pub fn cardmarket_link(game: TcgGame, refs: &MarketRefs, name_en: &str) -> MarketLink {
    if let Some(path) = refs.cardmarket_path.as_deref().filter(|p| !p.is_empty()) {
        let path: Vec<String> = path.split('/').map(url_encode).collect();
        return MarketLink {
            url: format!(
                "https://www.cardmarket.com/fr/{}/Products/Singles/{}",
                cardmarket_game_segment(game),
                path.join("/")
            ),
            exact: true,
        };
    }
    let query = refs
        .cardmarket_name
        .as_deref()
        .filter(|s| !s.is_empty())
        .unwrap_or(name_en);
    // Les crochets des noms Cardmarket (« Charizard [Fire Spin] ») gênent sa recherche.
    let query = query.split('[').next().unwrap_or(query).trim();
    MarketLink {
        url: format!(
            "https://www.cardmarket.com/fr/{}/Products/Search?searchString={}",
            cardmarket_game_segment(game),
            url_encode(query)
        ),
        exact: refs.cardmarket_name.is_some(),
    }
}

/// Identifiant TCGplayer d'un scellé : les identifiants du catalogue des scellés sont ceux de
/// TCGplayer (`pkmn-sealed-209437`).
pub fn sealed_tcgplayer_id(catalog_id: &str) -> Option<i64> {
    catalog_id.rsplit('-').next()?.parse().ok()
}

pub fn tcgplayer_link(product_id: i64) -> String {
    format!("https://www.tcgplayer.com/product/{product_id}")
}

impl PriceDexDb {
    /// Identifiants marchands d'un produit, enregistrés par le flux de prix.
    pub fn market_refs(&self, catalog_id: &str) -> Result<MarketRefs, DbError> {
        let conn = self.lock()?;
        let refs = conn
            .query_row(
                "SELECT cm_path, cm_product_id, cm_name, tcgplayer_id, versions FROM market_refs \
                 WHERE catalog_id = ?1",
                params![catalog_id],
                |r| {
                    Ok(MarketRefs {
                        cardmarket_path: r.get(0)?,
                        cardmarket_product_id: r.get::<_, Option<i64>>(1)?.filter(|id| *id > 0),
                        cardmarket_name: r.get(2)?,
                        tcgplayer_product_id: r.get(3)?,
                        versions: r.get::<_, Option<String>>(4)?.map(|codes| {
                            codes.split(',').filter_map(CardFinish::from_str_code).collect()
                        }),
                    })
                },
            )
            .optional()?;
        Ok(refs.unwrap_or_default())
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn d(s: &str) -> NaiveDate {
        parse_day(s).unwrap()
    }

    fn v(id: &str, t: Option<i64>, s: Option<i64>) -> DayValue {
        DayValue {
            catalog_id: id.into(),
            trend_cents: t,
            sales_cents: s,
            usd_cents: None,
        }
    }

    #[test]
    fn history_records_days_and_realigns_series() {
        let mut h = HistoryFile::new();
        h.record_day(d("2026-12-01"), &[v("a", Some(100), Some(90))]);
        h.record_day(d("2026-12-02"), &[v("b", Some(500), None)]);
        // Relancer le même jour remplace ses valeurs au lieu d'ajouter un jour.
        h.record_day(
            d("2026-12-02"),
            &[v("a", Some(120), None), v("b", Some(510), None)],
        );
        // Un jour plus ancien que le dernier est ignoré.
        h.record_day(d("2026-11-30"), &[v("a", Some(1), None)]);

        assert_eq!(h.days, vec!["2026-12-01", "2026-12-02"]);
        let tuples = |id: &str| {
            h.points(id)
                .into_iter()
                .map(|p| (p.day, p.trend_cents, p.sales_cents))
                .collect::<Vec<_>>()
        };
        assert_eq!(
            tuples("a"),
            vec![
                (d("2026-12-01"), Some(100), Some(90)),
                (d("2026-12-02"), Some(120), None)
            ]
        );
        assert_eq!(tuples("b"), vec![(d("2026-12-02"), Some(510), None)]);

        let json = serde_json::to_string(&h).unwrap();
        let back: HistoryFile = serde_json::from_str(&json).unwrap();
        assert_eq!(back.points("a"), h.points("a"));
        assert_eq!(back.points("b"), h.points("b"));
    }

    #[test]
    fn history_thins_old_days_to_one_per_week() {
        let mut h = HistoryFile::new();
        let start = d("2025-01-01");
        for i in 0..400 {
            let day = start + chrono::Duration::days(i);
            h.record_day(day, &[v("a", Some(1000 + i), None)]);
        }
        let today = start + chrono::Duration::days(399);
        h.thin(today);
        let recent = h
            .days
            .iter()
            .filter(|s| (today - d(s)).num_days() <= DAILY_RETENTION_DAYS)
            .count();
        assert_eq!(recent as i64, DAILY_RETENTION_DAYS + 1);
        let older = h.days.len() - recent;
        assert!((38..=42).contains(&older), "{older} semaines");
        // Le dernier jour est toujours là, et les séries restent alignées.
        assert_eq!(h.points("a").last().unwrap().trend_cents, Some(1399));
        assert_eq!(h.items["a"].t.len(), h.days.len());
    }

    #[test]
    fn history_from_before_a_correction_is_dropped() {
        let mut file = HistoryFile::new();
        let value = |t: i64| DayValue {
            catalog_id: "c".into(),
            trend_cents: Some(t),
            sales_cents: Some(t),
            usd_cents: None,
        };
        file.record_day(d("2026-12-21"), &[value(45_640)]);
        file.record_day(d("2026-12-22"), &[value(3_304)]);
        file.drop_incoherent("c", 3_304);
        let points = file.points("c");
        assert_eq!(points.len(), 1);
        assert_eq!(points[0].trend_cents, Some(3_304));
    }

    #[test]
    fn trends_prefer_real_history_and_ignore_cheap_noise() {
        let today = d("2026-12-31");
        let hist = |pairs: &[(i64, i64)]| {
            pairs
                .iter()
                .map(|(ago, c)| (today - chrono::Duration::days(*ago), *c))
                .collect::<Vec<_>>()
        };
        let candidates = vec![
            TrendCandidate {
                catalog_id: "up".into(),
                family: TrendFamily::Cards,
                history: hist(&[(8, 10_000), (7, 10_000), (0, 15_000)]),
                ..Default::default()
            },
            TrendCandidate {
                catalog_id: "down".into(),
                family: TrendFamily::Cards,
                history: hist(&[(7, 4_000), (0, 3_000)]),
                ..Default::default()
            },
            // Quelques centimes : exclu.
            TrendCandidate {
                catalog_id: "bulk".into(),
                family: TrendFamily::Cards,
                history: hist(&[(7, 10), (0, 90)]),
                ..Default::default()
            },
            // Sans historique : momentum des ventes 7 j / 30 j.
            TrendCandidate {
                catalog_id: "momentum".into(),
                family: TrendFamily::Cards,
                history: hist(&[(0, 2_200)]),
                avg1: Some(2_300),
                avg7: Some(2_400),
                avg30: Some(2_000),
                ..Default::default()
            },
            // Arcanin 12/99 (21/12/2026) : une vente atypique gonfle la moyenne 7 jours, mais les
            // ventes de la veille et TCGplayer la contredisent.
            TrendCandidate {
                catalog_id: "one_odd_sale".into(),
                family: TrendFamily::Cards,
                history: hist(&[(0, 12_748)]),
                avg1: Some(1_600),
                avg7: Some(16_792),
                avg30: Some(4_112),
                other_market: Some(311),
                ..Default::default()
            },
            // Cote remplacée par une estimation : hors tendances, même avec un historique.
            TrendCandidate {
                catalog_id: "estimated".into(),
                family: TrendFamily::Cards,
                history: hist(&[(30, 5_000), (7, 5_000), (0, 9_000)]),
                estimated: true,
                ..Default::default()
            },
            // Relevé aberrant dans l'historique (0,02 € puis retour à la normale, ou l'inverse).
            TrendCandidate {
                catalog_id: "glitch".into(),
                family: TrendFamily::Cards,
                history: hist(&[(7, 90_000), (0, 9_000)]),
                avg30: Some(8_800),
                ..Default::default()
            },
            TrendCandidate {
                catalog_id: "etb".into(),
                family: TrendFamily::Etb,
                history: hist(&[(30, 8_000), (0, 12_000)]),
                ..Default::default()
            },
        ];
        let trends = compute_trends(&candidates, Utc::now(), 10);
        let group = |f: TrendFamily, w: u32| {
            trends
                .groups
                .iter()
                .find(|g| g.family == f && g.window_days == w)
                .unwrap()
        };
        let cards7 = group(TrendFamily::Cards, 7);
        let ids: Vec<&str> = cards7.risers.iter().map(|t| t.catalog_id.as_str()).collect();
        assert_eq!(ids, vec!["up", "momentum"]);
        assert_eq!(cards7.risers[0].basis, TrendBasis::History);
        assert_eq!(cards7.risers[1].basis, TrendBasis::Momentum);
        assert_eq!(cards7.fallers.len(), 1);
        assert_eq!(cards7.fallers[0].catalog_id, "down");
        // Sans relevé d'il y a 30 jours, la liste 30 jours reste vide au lieu de répéter celle des 7 jours.
        assert!(group(TrendFamily::Cards, 30).risers.is_empty());
        assert!((cards7.risers[0].pct - 50.0).abs() < 0.01);
        assert_eq!(group(TrendFamily::Etb, 30).risers[0].catalog_id, "etb");
        assert!(group(TrendFamily::Etb, 7).risers.is_empty());
    }

    #[test]
    fn links_open_the_exact_product_when_known() {
        let exact = cardmarket_link(
            TcgGame::Pokemon,
            &MarketRefs {
                cardmarket_path: Some("Base-Set/Charizard-V2-BS4".into()),
                ..Default::default()
            },
            "Charizard",
        );
        assert_eq!(
            exact.url,
            "https://www.cardmarket.com/fr/Pokemon/Products/Singles/Base-Set/Charizard-V2-BS4"
        );
        assert!(exact.exact);

        let sealed = cardmarket_link(
            TcgGame::Pokemon,
            &MarketRefs {
                cardmarket_name: Some("Team Rocket Booster Box".into()),
                ..Default::default()
            },
            "Team Rocket Booster Box [Unlimited Edition]",
        );
        assert_eq!(
            sealed.url,
            "https://www.cardmarket.com/fr/Pokemon/Products/Search?searchString=Team%20Rocket%20Booster%20Box"
        );

        let fallback = cardmarket_link(TcgGame::Pokemon, &MarketRefs::default(), "Pikachu & Zekrom-GX");
        assert!(fallback.url.ends_with("searchString=Pikachu%20%26%20Zekrom-GX"));
        assert!(!fallback.exact);
        assert_eq!(sealed_tcgplayer_id("pkmn-jp-sealed-629197"), Some(629197));
        assert_eq!(
            history_bucket(ItemKind::Card, "pkmn-sv03.5-199", Some("pkmn-sv03.5")),
            "pkmn-sv03.5"
        );
        assert_eq!(
            history_bucket(ItemKind::Sealed, "pkmn-sealed-209437", None),
            "sealed-37"
        );
    }
}
