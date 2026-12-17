//! Génère le flux de prix quotidien `prices.json` à partir de TCGdex (Cardmarket + TCGplayer).
//!
//! Exécuté gratuitement chaque jour par GitHub Actions (`.github/workflows/prices.yml`),
//! le résultat est publié sur la branche `price-feed` et téléchargé par l'app au démarrage.
//!
//! Usage : `pricedex-pricefeed --catalog pricedex-catalog.db --out prices.json`

use std::path::PathBuf;
use std::sync::Arc;

use chrono::Utc;
use clap::Parser;
use pricedex_db::feed::{PriceFeed, PriceFeedEntry, PRICE_FEED_VERSION};
use pricedex_db::PriceDexDb;
use serde::Deserialize;
use tokio::sync::Semaphore;
use tokio::task::JoinSet;

#[derive(Debug, Parser)]
#[command(name = "pricedex-pricefeed", about = "Génère le flux de prix quotidien PriceDex")]
struct Cli {
    /// Snapshot SQLite du catalogue (liste des cartes à coter)
    #[arg(long)]
    catalog: PathBuf,
    /// Fichier JSON de sortie
    #[arg(long, default_value = "prices.json")]
    out: PathBuf,
    /// Requêtes TCGdex simultanées (rester raisonnable avec l'API gratuite)
    #[arg(long, default_value_t = 8)]
    concurrency: usize,
}

#[derive(Debug, Deserialize)]
struct CardWrapper {
    #[serde(default)]
    pricing: Option<Pricing>,
}

#[derive(Debug, Deserialize)]
struct Pricing {
    #[serde(default)]
    cardmarket: Option<Cardmarket>,
    #[serde(default)]
    tcgplayer: Option<TcgPlayer>,
}

#[derive(Debug, Deserialize)]
struct Cardmarket {
    #[serde(default)]
    low: Option<f64>,
    #[serde(default)]
    trend: Option<f64>,
    #[serde(default)]
    avg1: Option<f64>,
    #[serde(default)]
    avg7: Option<f64>,
    #[serde(default)]
    avg30: Option<f64>,
    #[serde(rename = "low-holo", default)]
    low_holo: Option<f64>,
    #[serde(rename = "trend-holo", default)]
    trend_holo: Option<f64>,
    #[serde(rename = "avg7-holo", default)]
    avg7_holo: Option<f64>,
    #[serde(rename = "avg30-holo", default)]
    avg30_holo: Option<f64>,
}

#[derive(Debug, Deserialize)]
struct TcgPlayer {
    #[serde(default)]
    holofoil: Option<TcgVariant>,
    #[serde(default)]
    normal: Option<TcgVariant>,
    #[serde(rename = "reverse-holofoil", default)]
    reverse: Option<TcgVariant>,
}

#[derive(Debug, Deserialize)]
struct TcgVariant {
    #[serde(rename = "marketPrice", default)]
    market_price: Option<f64>,
}

fn cents(v: Option<f64>) -> Option<i64> {
    v.filter(|x| x.is_finite() && *x > 0.0)
        .map(|x| (x * 100.0).round() as i64)
}

fn to_entry(catalog_id: String, pricing: Pricing) -> Option<PriceFeedEntry> {
    let mut e = PriceFeedEntry {
        catalog_id,
        ..Default::default()
    };
    if let Some(cm) = pricing.cardmarket {
        // Cartes uniquement holo : TCGdex renseigne les champs *-holo.
        e.cm_low = cents(cm.low).or(cents(cm.low_holo));
        e.cm_trend = cents(cm.trend).or(cents(cm.trend_holo));
        e.cm_avg1 = cents(cm.avg1);
        e.cm_avg7 = cents(cm.avg7).or(cents(cm.avg7_holo));
        e.cm_avg30 = cents(cm.avg30).or(cents(cm.avg30_holo));
        // Carte qui existe en normale et en reverse : les champs *-holo sont ceux de la reverse
        // (colonnes « Reverse Holo » du guide des prix Cardmarket).
        if cents(cm.trend).is_some() {
            e.cm_reverse_trend = cents(cm.trend_holo);
        }
    }
    if let Some(tp) = pricing.tcgplayer {
        e.tp_market_usd = [tp.holofoil, tp.normal, tp.reverse]
            .into_iter()
            .flatten()
            .find_map(|v| cents(v.market_price));
    }
    (e.reference_eur_cents().is_some() || e.tp_market_usd.is_some()).then_some(e)
}

async fn fetch_one(client: &reqwest::Client, catalog_id: &str) -> Option<Pricing> {
    let tcgdex_id = catalog_id.strip_prefix("pkmn-")?;
    let url = format!("https://api.tcgdex.net/v2/fr/cards/{tcgdex_id}");
    for attempt in 0..3 {
        match client.get(&url).send().await {
            Ok(resp) if resp.status().is_success() => {
                return resp.json::<CardWrapper>().await.ok()?.pricing;
            }
            Ok(resp) if resp.status().as_u16() == 404 => return None,
            _ => tokio::time::sleep(std::time::Duration::from_millis(500 * (attempt + 1))).await,
        }
    }
    None
}

#[tokio::main]
async fn main() -> Result<(), Box<dyn std::error::Error>> {
    let cli = Cli::parse();
    let db = PriceDexDb::open_file(&cli.catalog)?;
    let ids: Vec<String> = db
        .list_all_cards(100_000)?
        .into_iter()
        .map(|c| c.id)
        .filter(|id| id.starts_with("pkmn-"))
        .collect();
    eprintln!("Cotation de {} cartes via TCGdex…", ids.len());

    let client = reqwest::Client::builder()
        .user_agent("PriceDex-PriceFeed/0.3 (+https://github.com/opendocforge/pricedex)")
        .timeout(std::time::Duration::from_secs(20))
        .build()?;
    let sem = Arc::new(Semaphore::new(cli.concurrency.max(1)));
    let mut set = JoinSet::new();
    for id in ids {
        let client = client.clone();
        let sem = sem.clone();
        set.spawn(async move {
            let _permit = sem.acquire_owned().await.ok()?;
            let pricing = fetch_one(&client, &id).await?;
            to_entry(id, pricing)
        });
    }

    let mut entries = Vec::new();
    while let Some(res) = set.join_next().await {
        if let Ok(Some(e)) = res {
            entries.push(e);
        }
    }
    entries.sort_by(|a, b| a.catalog_id.cmp(&b.catalog_id));

    let feed = PriceFeed {
        version: PRICE_FEED_VERSION,
        generated_at: Utc::now(),
        source: "tcgdex:cardmarket+tcgplayer".into(),
        entries,
    };
    if let Some(parent) = cli.out.parent() {
        std::fs::create_dir_all(parent)?;
    }
    std::fs::write(&cli.out, serde_json::to_vec(&feed)?)?;
    eprintln!(
        "✓ {} cartes cotées → {}",
        feed.entries.len(),
        cli.out.display()
    );
    if feed.entries.is_empty() {
        return Err("aucun prix récupéré (TCGdex indisponible ?)".into());
    }
    Ok(())
}
