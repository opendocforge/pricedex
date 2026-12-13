use std::path::PathBuf;

use clap::Parser;
use pricedex_db::PriceDexDb;
use pricedex_importer::{ImportStats, TcgDexClient};
use tracing_subscriber::EnvFilter;

#[derive(Debug, Parser)]
#[command(
    name = "pricedex-importer",
    about = "Importe le catalogue Pokémon TCG (FR/EN/JP) depuis TCGdex dans un snapshot SQLite hors-ligne PriceDex"
)]
struct Cli {
    /// Chemin du fichier SQLite de destination (ex: assets/pricedex-catalog.db)
    #[arg(short, long, default_value = "pricedex-catalog.db")]
    output: PathBuf,

    /// Liste d'IDs d'extensions TCGdex à importer (ex: --sets sv03.5,sv08.5,swsh7).
    /// Si omis, importe les extensions récentes jusqu'à --limit-sets.
    #[arg(short, long, value_delimiter = ',')]
    sets: Option<Vec<String>>,

    /// Nombre maximum d'extensions à importer quand --sets n'est pas spécifié (0 = toutes)
    #[arg(long, default_value_t = 5)]
    limit_sets: usize,

    /// Télécharge les métadonnées détaillées (rareté, illustrateur, n° Pokédex) par carte
    #[arg(long, default_value_t = false)]
    fetch_details: bool,

    /// Télécharge l'image haute définition de chaque carte pour pré-calculer son dHash visuel hors-ligne
    #[arg(long, default_value_t = false)]
    compute_hashes: bool,

    /// Ignore les extensions déjà présentes dans la base de destination
    #[arg(long, default_value_t = false)]
    skip_existing: bool,
}

#[tokio::main]
async fn main() -> Result<(), Box<dyn std::error::Error>> {
    tracing_subscriber::fmt()
        .with_env_filter(EnvFilter::try_from_default_env().unwrap_or_else(|_| "info".into()))
        .init();

    let cli = Cli::parse();
    let db = PriceDexDb::open_file(&cli.output)?;
    let client = TcgDexClient::default();

    let existing_codes: std::collections::HashSet<String> = if cli.skip_existing {
        db.list_sets(None)?
            .into_iter()
            .filter_map(|s| s.id.strip_prefix("pkmn-").map(|x| x.to_string()))
            .collect()
    } else {
        std::collections::HashSet::new()
    };

    let mut target_sets: Vec<String> = match cli.sets {
        Some(list) if !list.is_empty() => list,
        _ => {
            tracing::info!("Récupération de la liste des extensions Pokémon TCG (FR) sur TCGdex...");
            let mut all = client.list_sets("fr").await?;
            all.reverse(); // Extensions les plus récentes en premier
            if cli.limit_sets > 0 {
                all.truncate(cli.limit_sets);
            }
            all.into_iter().map(|s| s.id).collect()
        }
    };
    if cli.skip_existing {
        target_sets.retain(|id| !existing_codes.contains(id));
        tracing::info!("{} nouvelles extensions à importer (--skip-existing).", target_sets.len());
    }

    let mut total = ImportStats::default();
    for set_id in &target_sets {
        tracing::info!("Import de l'extension '{set_id}' (FR/EN/JP)...");
        match client
            .import_set_into_db(&db, set_id, cli.fetch_details, cli.compute_hashes)
            .await
        {
            Ok(stats) => {
                total.sets_imported += stats.sets_imported;
                total.cards_imported += stats.cards_imported;
                total.hashes_computed += stats.hashes_computed;
                tracing::info!(
                    "  ✓ {set_id} : {} cartes importées ({} hashes visuels)",
                    stats.cards_imported,
                    stats.hashes_computed
                );
            }
            Err(err) => {
                tracing::warn!("  ✗ Échec sur '{set_id}' : {err}");
            }
        }
    }

    tracing::info!(
        "Snapshot hors-ligne prêt dans {:?} — {} extensions, {} cartes, {} empreintes visuelles.",
        cli.output,
        total.sets_imported,
        total.cards_imported,
        total.hashes_computed
    );

    Ok(())
}
