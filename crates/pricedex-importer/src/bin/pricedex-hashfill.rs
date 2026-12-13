//! Complète les empreintes visuelles `visual_hash` (dHash) manquantes dans un catalogue SQLite
//! en téléchargeant les miniatures `low.webp` à rythme modéré (respecte le CDN TCGdex).

use std::path::PathBuf;
use std::sync::Arc;
use std::time::Duration;

use clap::Parser;
use pricedex_db::PriceDexDb;
use tokio::sync::Semaphore;
use tokio::task::JoinSet;

#[derive(Debug, Parser)]
struct Cli {
    #[arg(long)]
    catalog: PathBuf,
    #[arg(long, default_value_t = 5)]
    concurrency: usize,
    #[arg(long, default_value_t = 60)]
    delay_ms: u64,
}

#[tokio::main]
async fn main() -> Result<(), Box<dyn std::error::Error>> {
    let cli = Cli::parse();
    let db = PriceDexDb::open_file(&cli.catalog)?;
    let cards = db.list_all_cards(100_000)?;
    let missing: Vec<_> = cards
        .into_iter()
        .filter(|c| c.visual_hash.is_none() && c.image_url.is_some())
        .collect();
    eprintln!("Calcul de {} empreintes dHash manquantes…", missing.len());

    let client = reqwest::Client::builder()
        .user_agent("PriceDex-HashFill/0.5 (+https://github.com/opendocforge/pricedex)")
        .timeout(Duration::from_secs(15))
        .build()?;
    let sem = Arc::new(Semaphore::new(cli.concurrency.max(1)));
    let mut set = JoinSet::new();

    for mut card in missing {
        let Some(url) = card.image_url.clone() else { continue };
        let fast_url = url.replace("/high.webp", "/low.webp");
        let client = client.clone();
        let sem = sem.clone();
        let delay = cli.delay_ms;
        set.spawn(async move {
            let _permit = sem.acquire_owned().await.ok()?;
            for attempt in 0..3u64 {
                if delay > 0 {
                    tokio::time::sleep(Duration::from_millis(delay * (attempt + 1))).await;
                }
                match client.get(&fast_url).send().await {
                    Ok(resp) if resp.status().is_success() => {
                        let bytes = resp.bytes().await.ok()?;
                        let hash = pricedex_vision::compute_dhash_from_flat_bytes(&bytes).ok()?;
                        card.visual_hash = Some(hash);
                        return Some(card);
                    }
                    Ok(resp) if resp.status().as_u16() == 404 => return None,
                    _ => tokio::time::sleep(Duration::from_millis(400 * (attempt + 1))).await,
                }
            }
            None
        });
    }

    let mut filled = 0usize;
    while let Some(res) = set.join_next().await {
        if let Ok(Some(card)) = res {
            if db.upsert_card(&card).is_ok() {
                filled += 1;
            }
        }
    }
    eprintln!("✓ {filled} nouvelles empreintes dHash calculées et enregistrées.");
    Ok(())
}
