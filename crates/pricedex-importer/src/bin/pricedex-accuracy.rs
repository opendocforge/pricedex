//! Mesure nos cotes contre les ventes : la tendance d'un jour, puis la moyenne des ventes que Cardmarket
//! publie les jours suivants, par niveau de confiance.
//!
//!     pricedex-accuracy --feed prices.json guide-19.json guide-22.json guide-23.json
//!
//! Les guides sont des `price_guide_6.json` de jours différents, du plus ancien au plus récent ; le flux dit
//! quelle carte correspond à quel produit et donne le prix américain. Une vente nouvelle se voit au changement
//! de la moyenne du jour (`avg1`). Cette moyenne mélange états et langues : l'écart mesuré majore celui d'une
//! carte en bon état.

use std::collections::{BTreeMap, HashMap};
use std::path::{Path, PathBuf};

use clap::Parser;
use pricedex_db::feed::{PriceFeed, PriceFeedEntry};
use pricedex_importer::market_sources::{cents, CmPriceEntry, CmPriceGuide};

#[derive(Parser)]
struct Args {
    #[arg(long)]
    feed: PathBuf,
    /// Cotes comptées à partir de ce prix (centimes).
    #[arg(long, default_value_t = 200)]
    min_cents: i64,
    #[arg(required = true, num_args = 2..)]
    guides: Vec<PathBuf>,
}

fn read<T: serde::de::DeserializeOwned>(path: &Path) -> Result<T, Box<dyn std::error::Error>> {
    Ok(serde_json::from_reader(std::io::BufReader::new(std::fs::File::open(path)?))?)
}

/// Tendance, plus bas, moyennes à 1, 7 et 30 jours d'une version de la carte.
type Prices = [Option<i64>; 5];

fn prices(p: &CmPriceEntry, holo: bool) -> Prices {
    let columns = if holo {
        [p.trend_holo, p.low_holo, p.avg1_holo, p.avg7_holo, p.avg30_holo]
    } else {
        [p.trend, p.low, p.avg1, p.avg7, p.avg30]
    };
    columns.map(cents)
}

/// Écarts (en part du prix de vente) d'un niveau.
fn report(name: &str, gaps: &mut [f64]) {
    if gaps.is_empty() {
        return;
    }
    gaps.sort_by(f64::total_cmp);
    let share = |max: f64| 100 * gaps.iter().filter(|g| **g <= max).count() / gaps.len();
    println!(
        "{name:<18} {:>6} cartes   écart médian {:>5.1} %   à 25 % près : {:>3} %",
        gaps.len(),
        gaps[gaps.len() / 2] * 100.0,
        share(0.25)
    );
}

fn main() -> Result<(), Box<dyn std::error::Error>> {
    let args = Args::parse();
    let feed: PriceFeed = read(&args.feed)?;
    let mut days: Vec<HashMap<i64, CmPriceEntry>> = Vec::new();
    for path in &args.guides {
        let guide: CmPriceGuide = read(path)?;
        days.push(guide.price_guides.into_iter().map(|p| (p.id_product, p)).collect());
    }
    let mut by_reason: BTreeMap<(u8, &str), Vec<f64>> = BTreeMap::new();
    let mut by_level: BTreeMap<u8, Vec<f64>> = BTreeMap::new();
    for entry in &feed.entries {
        let Some(product) = entry.cm_product_id else { continue };
        let Some(days) = days.iter().map(|d| d.get(&product)).collect::<Option<Vec<_>>>() else { continue };
        // Le flux ne dit pas quelle colonne il a retenue : c'est la plus proche de sa cote. Pas d'égalité
        // exacte, une partie des cotes vient de TCGdex, qui lit le guide à une autre heure.
        let Some(shown) = entry.cm_trend.filter(|c| *c > 0) else { continue };
        let distance = |holo: bool| {
            let trend = prices(days[days.len() - 1], holo)[0]?;
            Some((trend as f64 / shown as f64).ln().abs())
        };
        let nearest = [false, true].into_iter().filter_map(|holo| Some((holo, distance(holo)?)));
        let Some((holo, off)) = nearest.min_by(|a, b| a.1.total_cmp(&b.1)) else { continue };
        if off > 0.5 && !entry.estimated {
            continue;
        }
        let days: Vec<Prices> = days.into_iter().map(|p| prices(p, holo)).collect();
        let sales: Vec<i64> = days.windows(2).filter(|d| d[0][2] != d[1][2]).filter_map(|d| d[1][2]).collect();
        let [cm_trend, cm_low, cm_avg1, cm_avg7, cm_avg30] = days[0];
        let then = PriceFeedEntry { cm_trend, cm_low, cm_avg1, cm_avg7, cm_avg30, tp_market_usd: entry.tp_market_usd, ..Default::default() };
        let (Some((quote, _)), Some(confidence)) = (then.reference(), then.confidence()) else { continue };
        if sales.is_empty() || quote < args.min_cents {
            continue;
        }
        let sold = sales.iter().sum::<i64>() as f64 / sales.len() as f64;
        let gap = (quote as f64 - sold).abs() / sold;
        by_reason.entry((confidence.level(), confidence.as_str())).or_default().push(gap);
        by_level.entry(confidence.level()).or_default().push(gap);
    }
    let mut all: Vec<f64> = by_level.values().flatten().copied().collect();
    report("toutes", &mut all);
    for (level, gaps) in by_level.iter_mut().rev() {
        report(&format!("niveau {level}"), gaps);
    }
    for ((level, reason), gaps) in by_reason.iter_mut().rev() {
        report(&format!("{level} {reason}"), gaps);
    }
    Ok(())
}
