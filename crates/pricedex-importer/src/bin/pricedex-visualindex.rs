//! Ajoute à l'index visuel du scanner les cartes du catalogue qui n'y sont pas encore (nouvelles
//! extensions). À lancer avant chaque version : une carte absente de l'index ne peut pas être
//! reconnue sur une photo. Les images sont téléchargées à rythme modéré, résumées, puis oubliées.

use std::path::PathBuf;
use std::sync::Arc;
use std::time::Duration;

use clap::Parser;
use pricedex_db::PriceDexDb;
use pricedex_vision::VisualIndex;
use tokio::sync::Semaphore;
use tokio::task::JoinSet;

#[derive(Debug, Parser)]
struct Cli {
    #[arg(long)]
    catalog: PathBuf,
    #[arg(long, default_value = "crates/pricedex-vision/data/visual-index.bin")]
    index: PathBuf,
    #[arg(long, default_value_t = 5)]
    concurrency: usize,
    #[arg(long, default_value_t = 60)]
    delay_ms: u64,
    /// Cartes dont l'image du catalogue a été corrigée ou retirée : leur empreinte est refaite, ou
    /// oubliée quand il n'y a plus d'image.
    #[arg(long, value_delimiter = ',')]
    redo: Vec<String>,
    /// Compte les cartes manquantes sans rien télécharger ni écrire.
    #[arg(long)]
    dry_run: bool,
}

#[tokio::main]
async fn main() -> Result<(), Box<dyn std::error::Error>> {
    let cli = Cli::parse();
    let source = std::fs::read(&cli.index)?;
    let index = Arc::new(VisualIndex::parse(&source).ok_or("index visuel illisible")?);

    let db = PriceDexDb::open_file(&cli.catalog)?;
    // Les cartes du jeu mobile n'existent pas en papier : le scanner les ignore.
    let digital: Vec<String> =
        db.list_sets(None)?.into_iter().filter(|s| s.series.contains("Pokémon Pocket")).map(|s| s.id).collect();
    let missing: Vec<(String, String)> = db
        .list_all_cards(250_000)?
        .into_iter()
        .filter(|c| (index.position(&c.id).is_none() || cli.redo.contains(&c.id)) && !digital.contains(&c.set_id))
        .filter_map(|c| c.image_url.map(|url| (c.id, url)))
        .collect();
    eprintln!("{} cartes dans l'index, {} à ajouter", index.len(), missing.len());
    if cli.dry_run || (missing.is_empty() && cli.redo.is_empty()) {
        return Ok(());
    }

    let client =
        reqwest::Client::builder().user_agent("catalog-visual-index/1").timeout(Duration::from_secs(15)).build()?;
    let slots = Arc::new(Semaphore::new(cli.concurrency.max(1)));
    let mut tasks = JoinSet::new();
    for (id, url) in missing {
        let (client, slots, index) = (client.clone(), slots.clone(), index.clone());
        let delay = Duration::from_millis(cli.delay_ms);
        tasks.spawn(async move {
            let _slot = slots.acquire_owned().await.ok()?;
            let small = url.replace("/high.webp", "/low.webp");
            for attempt in 1..=3u32 {
                tokio::time::sleep(delay * attempt).await;
                match client.get(&small).send().await {
                    Ok(answer) if answer.status().is_success() => {
                        let picture = image::load_from_memory(&answer.bytes().await.ok()?).ok()?;
                        return Some((id, index.signature_of(&picture)));
                    }
                    Ok(answer) if answer.status().is_client_error() => return None,
                    _ => {}
                }
            }
            None
        });
    }
    let total = tasks.len();
    let mut added = Vec::new();
    while let Some(done) = tasks.join_next().await {
        added.extend(done.ok().flatten());
    }
    let updated = VisualIndex::with_added(&source, &cli.redo, &added).ok_or("index visuel illisible")?;
    std::fs::write(&cli.index, updated)?;
    eprintln!("{} cartes ajoutées, {} images indisponibles", added.len(), total - added.len());
    Ok(())
}
