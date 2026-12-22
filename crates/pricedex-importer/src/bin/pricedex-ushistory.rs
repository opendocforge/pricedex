//! Historique des prix américains depuis février 2024 (`us/<seau>.json` sur la branche `price-feed`).
//!
//! Cardmarket ne publie que les prix du jour : la courbe européenne ne commence que le jour où le flux
//! l'a relevée. tcgcsv.com garde en revanche une archive par jour des prix TCGplayer depuis le
//! 8 février 2024. On en lit une par semaine : la première exécution remonte tout l'historique, les
//! suivantes n'ajoutent que la dernière semaine.
//!
//! Usage : `pricedex-ushistory --catalog /tmp/catalog.db --feed feed/prices.json --dir feed/us`

use std::collections::{BTreeMap, HashMap, HashSet};
use std::io::Cursor;
use std::path::{Path, PathBuf};
use std::sync::Arc;
use std::time::Duration;

use chrono::{NaiveDate, Utc};
use clap::Parser;
use pricedex_db::feed::PriceFeed;
use pricedex_db::market::{history_bucket, sealed_tcgplayer_id, DayValue, HistoryFile, HISTORY_VERSION};
use pricedex_db::PriceDexDb;
use pricedex_domain::{CardFinish, ItemKind};
use pricedex_importer::market_sources::{TcgcsvList, TcgcsvPrice};
use pricedex_importer::tcgplayer_cards::{card_market_cents, PricesByProduct};
use serde::{Deserialize, Serialize};

const ARCHIVE_URL: &str = "https://tcgcsv.com/archive/tcgplayer";
/// Première archive publiée.
const FIRST_DAY: &str = "2024-02-08";
/// Pokémon, One Piece, Lorcana, Pokémon Japon.
const CATEGORIES: [&str; 4] = ["3", "68", "71", "85"];
const STEP_DAYS: usize = 7;
/// Entre deux archives : le site est gratuit.
const PAUSE: Duration = Duration::from_secs(2);
/// Après un « trop de requêtes ».
const LONG_PAUSE: Duration = Duration::from_secs(60);

#[derive(Debug, Parser)]
#[command(name = "pricedex-ushistory", about = "Historique hebdomadaire des prix américains")]
struct Cli {
    /// Snapshot SQLite du catalogue
    #[arg(long)]
    catalog: PathBuf,
    /// Flux de prix du jour : il porte la fiche TCGplayer de chaque produit
    #[arg(long)]
    feed: PathBuf,
    /// Dossier de l'historique américain (lu, complété, puis réécrit)
    #[arg(long)]
    dir: PathBuf,
    /// Dossier des archives : lues si elles y sont, sinon téléchargées et gardées
    #[arg(long)]
    archives: Option<PathBuf>,
    /// Repartir de la première archive
    #[arg(long)]
    rebuild: bool,
}

/// Jours déjà lus, y compris ceux dont l'archive manque.
#[derive(Debug, Default, Serialize, Deserialize)]
struct Index {
    days: Vec<NaiveDate>,
}

/// Produit suivi.
struct Target {
    catalog_id: String,
    bucket: String,
    product_id: i64,
    /// Holo dans le catalogue ; `None` pour un scellé.
    holo: Option<bool>,
}

/// Prix des ventes des produits demandés, un jour donné : rang dans `targets`, centimes de dollar.
type DayPrices = Vec<(usize, i64)>;

fn targets(db: &PriceDexDb, feed: &PriceFeed) -> Result<Vec<Target>, Box<dyn std::error::Error>> {
    let cards: HashMap<String, (String, bool)> = db
        .list_all_cards(200_000)?
        .into_iter()
        .map(|c| (c.id, (c.set_id, c.default_finish != CardFinish::Normal)))
        .collect();
    let mut out: Vec<Target> = feed
        .entries
        .iter()
        .filter_map(|e| {
            let (set, holo) = cards.get(&e.catalog_id)?;
            Some(Target {
                catalog_id: e.catalog_id.clone(),
                bucket: history_bucket(ItemKind::Card, &e.catalog_id, Some(set)),
                product_id: e.tcgplayer_id?,
                holo: Some(*holo),
            })
        })
        .collect();
    out.extend(db.list_sealed_products()?.into_iter().filter_map(|s| {
        Some(Target {
            bucket: history_bucket(ItemKind::Sealed, &s.id, None),
            product_id: sealed_tcgplayer_id(&s.id)?,
            catalog_id: s.id,
            holo: None,
        })
    }));
    Ok(out)
}

/// Jours à lire : un par semaine depuis la première archive, jusqu'à la veille (celle du jour ne paraît
/// que le soir), sans ceux déjà lus.
fn days_to_read(known: &[NaiveDate], today: NaiveDate) -> Vec<NaiveDate> {
    let first: NaiveDate = FIRST_DAY.parse().expect("date valide");
    let last = known.iter().max();
    first
        .iter_days()
        .step_by(STEP_DAYS)
        .take_while(|d| *d < today)
        .filter(|d| last.is_none_or(|last| d > last))
        .collect()
}

/// Fichier de prix d'une des catégories suivies : `2026-12-20/3/604/prices`.
fn is_price_file(name: &str) -> bool {
    let mut parts = name.split('/').skip(1);
    parts.next().is_some_and(|category| CATEGORIES.contains(&category))
        && parts.nth(1) == Some("prices")
        && parts.next().is_none()
}

fn read_archive(bytes: &[u8], targets: &[Target]) -> Result<DayPrices, String> {
    let wanted: HashSet<i64> = targets.iter().map(|t| t.product_id).collect();
    let mut prices = PricesByProduct::new();
    let mut files = 0;
    let mut archive = sevenz_rust2::ArchiveReader::new(Cursor::new(bytes), sevenz_rust2::Password::empty())
        .map_err(|e| e.to_string())?;
    archive
        .for_each_entries(|entry, reader| {
            if is_price_file(entry.name()) {
                let mut content = Vec::new();
                reader.read_to_end(&mut content)?;
                if let Ok(list) = serde_json::from_slice::<TcgcsvList<TcgcsvPrice>>(&content) {
                    files += 1;
                    for p in list.results.into_iter().filter(|p| wanted.contains(&p.product_id)) {
                        prices.entry(p.product_id).or_default().push(p);
                    }
                }
            }
            Ok(true)
        })
        .map_err(|e| e.to_string())?;
    if files == 0 {
        return Err("aucun fichier de prix".into());
    }
    Ok(targets
        .iter()
        .enumerate()
        .filter_map(|(i, t)| {
            let list = prices.get(&t.product_id)?;
            let cents = match t.holo {
                Some(holo) => card_market_cents(list, holo),
                None => list.iter().find_map(TcgcsvPrice::sold_cents),
            };
            Some((i, cents?))
        })
        .collect())
}

/// `Ok(None)` : cette archive n'existe pas.
async fn fetch(client: &reqwest::Client, cache: Option<&Path>, day: NaiveDate) -> Result<Option<Vec<u8>>, String> {
    let name = format!("prices-{day}.ppmd.7z");
    let cached = cache.map(|dir| dir.join(&name));
    if let Some(bytes) = cached.as_ref().and_then(|p| std::fs::read(p).ok()) {
        return Ok(Some(bytes));
    }
    let url = format!("{ARCHIVE_URL}/{name}");
    let mut last = String::new();
    for attempt in 0..4u64 {
        tokio::time::sleep(PAUSE + Duration::from_secs(5 * attempt)).await;
        match client.get(&url).send().await {
            Ok(r) if r.status().as_u16() == 404 => return Ok(None),
            Ok(r) if r.status().is_success() => match r.bytes().await {
                Ok(bytes) => {
                    if let Some(path) = cached {
                        let _ = std::fs::write(path, &bytes);
                    }
                    return Ok(Some(bytes.to_vec()));
                }
                Err(e) => last = e.to_string(),
            },
            Ok(r) => {
                last = format!("HTTP {}", r.status());
                if r.status().as_u16() == 429 {
                    tokio::time::sleep(LONG_PAUSE).await;
                }
            }
            Err(e) => last = e.to_string(),
        }
    }
    Err(format!("{url} : {last}"))
}

/// Lit les jours demandés. Une panne arrête la lecture : les jours suivants le seront la prochaine fois.
async fn read_days(cli: &Cli, days: &[NaiveDate], targets: Arc<Vec<Target>>) -> BTreeMap<NaiveDate, DayPrices> {
    let client = reqwest::Client::builder()
        .timeout(Duration::from_secs(120))
        .user_agent("price-history/1 (weekly, free companion app)")
        .build()
        .expect("client HTTP");
    let slots = std::thread::available_parallelism().map_or(2, usize::from).min(4);
    let mut out = BTreeMap::new();
    'days: for chunk in days.chunks(slots) {
        let mut reading = Vec::new();
        for day in chunk {
            let bytes = match fetch(&client, cli.archives.as_deref(), *day).await {
                Ok(Some(bytes)) => bytes,
                Ok(None) => {
                    eprintln!("⚠ pas d'archive le {day}");
                    out.insert(*day, DayPrices::new());
                    continue;
                }
                Err(e) => {
                    eprintln!("⚠ {e} : la suite sera lue la prochaine fois");
                    drain(reading, &mut out).await;
                    break 'days;
                }
            };
            let targets = targets.clone();
            reading.push((*day, tokio::task::spawn_blocking(move || read_archive(&bytes, &targets))));
        }
        drain(reading, &mut out).await;
        eprintln!("… {} semaines lues sur {}", out.len(), days.len());
    }
    out
}

type Reading = (NaiveDate, tokio::task::JoinHandle<Result<DayPrices, String>>);

async fn drain(reading: Vec<Reading>, out: &mut BTreeMap<NaiveDate, DayPrices>) {
    for (day, task) in reading {
        let prices = match task.await {
            Ok(Ok(prices)) => prices,
            Ok(Err(e)) => {
                eprintln!("⚠ archive du {day} illisible : {e}");
                DayPrices::new()
            }
            Err(e) => {
                eprintln!("⚠ archive du {day} : {e}");
                DayPrices::new()
            }
        };
        out.insert(day, prices);
    }
}

fn load_files(dir: &Path) -> std::io::Result<BTreeMap<String, HistoryFile>> {
    let mut files = BTreeMap::new();
    for item in std::fs::read_dir(dir)? {
        let path = item?.path();
        let Some(bucket) = path.file_name().and_then(|n| n.to_str()?.strip_suffix(".json")) else { continue };
        if bucket != "index" {
            files.insert(bucket.to_string(), serde_json::from_slice(&std::fs::read(&path)?)?);
        }
    }
    Ok(files)
}

fn add_day(files: &mut BTreeMap<String, HistoryFile>, day: NaiveDate, prices: &[(usize, i64)], targets: &[Target]) {
    let mut by_bucket: HashMap<&str, Vec<DayValue>> = HashMap::new();
    for (i, cents) in prices {
        let t = &targets[*i];
        by_bucket.entry(&t.bucket).or_default().push(DayValue {
            catalog_id: t.catalog_id.clone(),
            trend_cents: None,
            sales_cents: None,
            usd_cents: Some(*cents),
        });
    }
    for (bucket, values) in by_bucket {
        files
            .entry(bucket.to_string())
            .or_insert_with(|| HistoryFile { v: HISTORY_VERSION, ..Default::default() })
            .record_day(day, &values);
    }
}

/// Efface un relevé plus de trois fois au-dessus, ou au-dessous, de ceux d'avant et d'après : une vente
/// isolée, ou le prix d'une autre version de la carte cette semaine-là.
fn drop_spikes(prices: &mut [Option<i64>]) {
    let known: Vec<(usize, i64)> = prices.iter().enumerate().filter_map(|(i, p)| Some((i, (*p)?))).collect();
    let Some(mut before) = known.first().map(|(_, cents)| *cents) else { return };
    for w in known.windows(2).skip(1) {
        let ((i, cents), after) = (w[0], w[1].1);
        let above = cents > 3 * before.max(after);
        let below = cents * 3 < before.min(after);
        // Sous 1 $, quelques cents suffisent à tripler un prix.
        if (above || below) && cents.max(before) > 100 {
            prices[i] = None;
        } else {
            before = cents;
        }
    }
}

#[tokio::main]
async fn main() -> Result<(), Box<dyn std::error::Error>> {
    let cli = Cli::parse();
    std::fs::create_dir_all(&cli.dir)?;
    if let Some(dir) = &cli.archives {
        std::fs::create_dir_all(dir)?;
    }
    let index_path = cli.dir.join("index.json");
    let mut index: Index = match std::fs::read(&index_path) {
        Ok(bytes) if !cli.rebuild => serde_json::from_slice(&bytes)?,
        _ => Index::default(),
    };
    let days = days_to_read(&index.days, Utc::now().date_naive());
    if days.is_empty() {
        eprintln!("✓ historique américain à jour ({} semaines)", index.days.len());
        return Ok(());
    }

    let copy = std::env::temp_dir().join(format!("pepite-us-{}.db", std::process::id()));
    std::fs::copy(&cli.catalog, &copy)?;
    let feed: PriceFeed = serde_json::from_slice(&std::fs::read(&cli.feed)?)?;
    let targets = PriceDexDb::open_file(&copy).map_err(Into::into).and_then(|db| targets(&db, &feed));
    for suffix in ["", "-wal", "-shm"] {
        let _ = std::fs::remove_file(format!("{}{suffix}", copy.display()));
    }
    let targets = Arc::new(targets?);
    eprintln!("{} produits suivis, {} semaines à lire", targets.len(), days.len());

    let mut files = if index.days.is_empty() { BTreeMap::new() } else { load_files(&cli.dir)? };
    let read = read_days(&cli, &days, targets.clone()).await;
    if read.values().all(Vec::is_empty) {
        return Err("aucune archive lue".into());
    }
    for (day, prices) in &read {
        add_day(&mut files, *day, prices, &targets);
        index.days.push(*day);
    }
    files.values_mut().flat_map(|f| f.items.values_mut()).for_each(|s| drop_spikes(&mut s.u));
    if cli.rebuild {
        // Les seaux disparus ne doivent pas rester.
        for item in std::fs::read_dir(&cli.dir)? {
            let path = item?.path();
            if path.extension().is_some_and(|e| e == "json") {
                std::fs::remove_file(path)?;
            }
        }
    }
    for (bucket, file) in &files {
        std::fs::write(cli.dir.join(format!("{bucket}.json")), serde_json::to_vec(file)?)?;
    }
    std::fs::write(&index_path, serde_json::to_vec(&index)?)?;
    let products: usize = files.values().map(|f| f.items.len()).sum();
    eprintln!("✓ {products} produits suivis sur {} semaines", index.days.len());
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;

    fn day(s: &str) -> NaiveDate {
        s.parse().unwrap()
    }

    #[test]
    fn one_archive_a_week_is_read_and_never_twice() {
        let all = days_to_read(&[], day("2024-02-23"));
        assert_eq!(all, [day("2024-02-08"), day("2024-02-15"), day("2024-02-22")]);
        assert_eq!(days_to_read(&all[..2], day("2024-02-23")), [day("2024-02-22")]);
        assert!(days_to_read(&all, day("2024-02-29")).is_empty());
        assert!(is_price_file("2026-12-20/3/604/prices"));
        assert!(!is_price_file("2026-12-20/1/604/prices") && !is_price_file("2026-12-20/3/604"));
    }

    #[test]
    fn a_lonely_price_is_dropped_but_a_real_rise_stays() {
        let mut prices = [Some(700), Some(4_133), None, Some(709), Some(3_000), Some(3_100)];
        drop_spikes(&mut prices);
        assert_eq!(prices, [Some(700), None, None, Some(709), Some(3_000), Some(3_100)]);
        let mut small = [Some(12), Some(60), Some(15)];
        drop_spikes(&mut small);
        assert_eq!(small[1], Some(60));
    }

    #[test]
    fn an_archive_gives_the_price_of_the_version_in_the_catalog() {
        let list = r#"{"results":[
            {"productId":1,"marketPrice":3.5,"subTypeName":"Normal"},
            {"productId":1,"marketPrice":9.99,"subTypeName":"Holofoil"},
            {"productId":2,"marketPrice":null,"lowPrice":100000.0,"highPrice":100000.0,"subTypeName":"Normal"},
            {"productId":3,"marketPrice":42.0,"subTypeName":"Normal"}]}"#;
        let mut writer = sevenz_rust2::ArchiveWriter::new(Cursor::new(Vec::new())).unwrap();
        writer.set_content_methods(vec![sevenz_rust2::EncoderMethod::COPY.into()]);
        for (name, content) in [("2024-02-08/3/604/prices", list), ("2024-02-08/1/9/prices", "{}")] {
            writer
                .push_archive_entry(sevenz_rust2::ArchiveEntry::new_file(name), Some(content.as_bytes()))
                .unwrap();
        }
        let bytes = writer.finish().unwrap().into_inner();

        let target = |id: &str, product_id, holo| Target {
            catalog_id: id.into(),
            bucket: "pkmn-base1".into(),
            product_id,
            holo,
        };
        let targets = [target("holo", 1, Some(true)), target("annonce", 2, None), target("coffret", 3, None)];
        let prices = read_archive(&bytes, &targets).unwrap();
        assert_eq!(prices, [(0, 999), (2, 4200)]);

        let mut files = BTreeMap::new();
        add_day(&mut files, day("2024-02-08"), &prices, &targets);
        add_day(&mut files, day("2024-02-15"), &[(0, 1200)], &targets);
        let points: Vec<_> = files["pkmn-base1"].points("holo").iter().map(|p| p.usd_cents).collect();
        assert_eq!(points, [Some(999), Some(1200)]);
        let json = serde_json::to_string(&files["pkmn-base1"]).unwrap();
        assert!(json.contains(r#""holo":{"u":[999,1200]}"#), "{json}");
    }
}
