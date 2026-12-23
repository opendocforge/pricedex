//! Précision des cotes : celle de la veille contre les ventes que Cardmarket publie ensuite.
//!
//! Le générateur du flux ajoute chaque jour ses comparaisons à `accuracy.json` (branche `price-feed`), et
//! met le résumé des derniers jours dans `prices.json`, où l'app le lit.
//!
//! Une vente nouvelle se voit au changement de la moyenne du jour (`avg1`). Cette moyenne mélange états et
//! langues : l'écart mesuré majore celui d'une carte en bon état.

use std::collections::{BTreeMap, HashMap};

use chrono::{DateTime, Duration, NaiveDate, Utc};
use serde::{Deserialize, Serialize};

use crate::feed::PriceFeedEntry;

pub const ACCURACY_VERSION: u32 = 1;
/// Jours résumés dans l'app.
const KEPT_DAYS: i64 = 30;
/// Sous ce prix (centimes), quelques centimes d'écart font un gros pourcentage.
const MIN_CENTS: i64 = 200;
/// Une cote plus vieille ne dit plus rien des ventes du jour.
const MAX_QUOTE_AGE_DAYS: i64 = 3;
/// Dernière case d'un histogramme : 100 % d'écart et plus.
const LAST_BIN: usize = 100;
/// En dessous, l'écart médian d'un groupe change trop d'un jour à l'autre pour être montré.
const MIN_COMPARED: u32 = 100;

/// Comparaisons d'un jour : pour chaque niveau de confiance, combien de cotes à moins de 1 %, 2 %…
#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct AccuracyDay {
    pub day: NaiveDate,
    pub levels: BTreeMap<u8, Vec<u32>>,
}

/// `accuracy.json` : de quoi refaire le résumé, jour par jour.
#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct AccuracyFile {
    pub v: u32,
    pub days: Vec<AccuracyDay>,
}

/// Écart d'un groupe de cotes avec les ventes suivantes.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
pub struct Gap {
    /// Cotes comparées.
    pub n: u32,
    /// Une cote sur deux est à moins de ce pourcentage des ventes suivantes.
    pub median: u32,
}

/// Résumé des derniers jours, publié avec les prix.
#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct PriceAccuracy {
    pub from: NaiveDate,
    pub to: NaiveDate,
    pub all: Gap,
    /// Par niveau de confiance (3 : fiable, 1 : fragile), sans ceux qui ont trop peu de comparaisons.
    pub levels: BTreeMap<u8, Gap>,
}

impl Default for AccuracyFile {
    fn default() -> Self {
        Self { v: ACCURACY_VERSION, days: Vec::new() }
    }
}

fn gap_of(bins: &[u32]) -> Option<Gap> {
    let n: u32 = bins.iter().sum();
    let mut seen = 0;
    let median = bins.iter().position(|count| {
        seen += count;
        2 * seen >= n
    })?;
    (n >= MIN_COMPARED).then_some(Gap { n, median: median as u32 + 1 })
}

fn add(into: &mut Vec<u32>, bins: &[u32]) {
    into.resize(into.len().max(bins.len()), 0);
    for (total, count) in into.iter_mut().zip(bins) {
        *total += count;
    }
}

impl AccuracyFile {
    /// Compare les cotes publiées à `quoted_at` aux ventes apparues depuis, et rend leur nombre.
    ///
    /// Ne compte que les cartes d'au moins 2 € restées sur la même fiche Cardmarket. Relancé le même jour, il
    /// complète la mesure : seules les moyennes changées depuis le flux précédent comptent.
    pub fn record<'a>(
        &mut self,
        quoted: &[PriceFeedEntry],
        quoted_at: DateTime<Utc>,
        now: impl IntoIterator<Item = &'a PriceFeedEntry>,
        at: DateTime<Utc>,
    ) -> usize {
        if at - quoted_at > Duration::days(MAX_QUOTE_AGE_DAYS) {
            return 0;
        }
        let quoted: HashMap<&str, &PriceFeedEntry> = quoted.iter().map(|e| (e.catalog_id.as_str(), e)).collect();
        let mut levels: BTreeMap<u8, Vec<u32>> = BTreeMap::new();
        let mut compared = 0;
        for e in now {
            let Some(before) = quoted.get(e.catalog_id.as_str()) else { continue };
            let Some(sold) = e.cm_avg1.filter(|c| *c > 0 && before.cm_avg1 != Some(*c)) else { continue };
            if e.cm_product_id.is_none() || e.cm_product_id != before.cm_product_id {
                continue;
            }
            // Sans tendance ni moyenne, `reference` est une annonce : le niveau le dit déjà.
            let (Some((quote, _)), Some(confidence)) = (before.reference(), before.confidence()) else { continue };
            if quote < MIN_CENTS {
                continue;
            }
            let bin = (100 * (quote - sold).abs() / sold).min(LAST_BIN as i64) as usize;
            let bins = levels.entry(confidence.level()).or_default();
            bins.resize(bins.len().max(bin + 1), 0);
            bins[bin] += 1;
            compared += 1;
        }
        let today = at.date_naive();
        self.days.retain(|d| (today - d.day).num_days() < KEPT_DAYS);
        if compared > 0 {
            match self.days.iter_mut().find(|d| d.day == today) {
                Some(day) => {
                    for (level, bins) in &levels {
                        add(day.levels.entry(*level).or_default(), bins);
                    }
                }
                None => self.days.push(AccuracyDay { day: today, levels }),
            }
        }
        compared
    }

    /// Résumé de tous les jours gardés, `None` tant qu'il y a trop peu de comparaisons.
    pub fn summary(&self) -> Option<PriceAccuracy> {
        let mut levels: BTreeMap<u8, Vec<u32>> = BTreeMap::new();
        let mut all = Vec::new();
        for (level, bins) in self.days.iter().flat_map(|d| &d.levels) {
            add(levels.entry(*level).or_default(), bins);
            add(&mut all, bins);
        }
        Some(PriceAccuracy {
            from: self.days.iter().map(|d| d.day).min()?,
            to: self.days.iter().map(|d| d.day).max()?,
            all: gap_of(&all)?,
            levels: levels.iter().filter_map(|(level, bins)| Some((*level, gap_of(bins)?))).collect(),
        })
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    /// Carte fiable à 10 €, dont la moyenne des ventes du jour est `sold`.
    fn card(id: usize, sold: i64) -> PriceFeedEntry {
        PriceFeedEntry {
            catalog_id: format!("c{id}"),
            cm_product_id: Some(id as i64 + 1),
            cm_low: Some(800),
            cm_trend: Some(1_000),
            cm_avg1: Some(sold),
            cm_avg7: Some(1_000),
            cm_avg30: Some(1_000),
            tp_market_usd: Some(1_080),
            ..Default::default()
        }
    }

    fn at(day: u32) -> DateTime<Utc> {
        NaiveDate::from_ymd_opt(2026, 12, day).unwrap().and_hms_opt(13, 30, 0).unwrap().and_utc()
    }

    #[test]
    fn half_of_the_quotes_are_within_the_median() {
        let before: Vec<_> = (0..200).map(|i| card(i, 1_000)).collect();
        // Vendues 10 % sous la cote (écart de 11,1 %) pour 120 cartes, moitié moins cher pour 60, pas vendues
        // pour 20.
        let after: Vec<_> =
            (0..200).map(|i| card(i, if i < 120 { 900 } else if i < 180 { 500 } else { 1_000 })).collect();
        let mut file = AccuracyFile::default();
        assert_eq!(file.record(&before, at(23), &after, at(24)), 180);
        let summary = file.summary().unwrap();
        assert_eq!(summary.all, Gap { n: 180, median: 12 });
        assert_eq!(summary.levels, BTreeMap::from([(3, Gap { n: 180, median: 12 })]));
        assert_eq!((summary.from, summary.to), (at(24).date_naive(), at(24).date_naive()));
    }

    #[test]
    fn a_second_run_adds_only_what_changed() {
        let day = |sold: i64| (0..150).map(|i| card(i, sold)).collect::<Vec<_>>();
        let mut file = AccuracyFile::default();
        assert_eq!(file.record(&day(1_000), at(23), &day(900), at(24)), 150);
        assert_eq!(file.record(&day(900), at(24), &day(900), at(24)), 0);
        assert_eq!(file.record(&day(900), at(24), &day(950), at(24)), 150);
        assert_eq!((file.days.len(), file.summary().unwrap().all.n), (1, 300));
        // Un flux trop vieux ne se compare pas, un mois après il ne reste que les jours récents.
        assert_eq!(file.record(&day(950), at(24), &day(800), at(28)), 0);
        let later = at(24) + Duration::days(29);
        file.record(&day(950), later, &day(800), later + Duration::days(1));
        assert_eq!((file.days.len(), file.days[0].day), (1, (later + Duration::days(1)).date_naive()));
    }

    #[test]
    fn a_card_on_another_product_or_worth_cents_is_left_out() {
        let mut moved = card(0, 900);
        moved.cm_product_id = Some(99);
        let cheap = |sold| PriceFeedEntry { cm_trend: Some(150), cm_avg7: Some(150), cm_avg30: Some(150), ..card(1, sold) };
        let mut file = AccuracyFile::default();
        assert_eq!(file.record(&[card(0, 1_000), cheap(150)], at(23), &[moved, cheap(120)], at(24)), 0);
        assert_eq!(file.summary(), None);
        // Trop peu de ventes pour un pourcentage honnête.
        assert_eq!(file.record(&[card(0, 1_000)], at(23), &[card(0, 900)], at(24)), 1);
        assert_eq!(file.summary(), None);
    }
}
