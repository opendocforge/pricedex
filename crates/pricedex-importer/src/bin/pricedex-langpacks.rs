//! Prépare les cartes coréennes et chinoises que l'app ajoute à la demande : `packs.json` (sommaire),
//! `pack-kr.json`, `pack-tw.json`, `pack-cn.json`, et `prices-cn.json`, les cotes du chinois simplifié.
//!
//! Une source en panne, ou qui perd un dixième de ses cartes, laisse les fichiers de la veille en place.

use std::path::{Path, PathBuf};

use chrono::Utc;
use clap::Parser;
use pricedex_db::feed::{PriceFeed, PRICE_FEED_VERSION};
use pricedex_db::language_packs::{LanguagePack, PackIndex, PackInfo, LANGUAGE_PACK_VERSION};
use pricedex_db::PriceDexDb;
use pricedex_domain::{Card, CardLanguage, CardSet};
use pricedex_importer::asian_cards::{self, read_open_cards, Japan};
use pricedex_importer::catalog_builder::Translator;
use pricedex_importer::chinese_cards;
use pricedex_importer::download::load_or_fetch;
use pricedex_importer::market_sources::{
    CmPriceGuide, CmProductList, CARDMARKET_NONSINGLES_URL, CARDMARKET_PRICE_GUIDE_URL, CARDMARKET_SINGLES_URL,
};
use serde::de::DeserializeOwned;
use serde::Serialize;

const CHINESE_PRICES: &str = "prices-cn.json";

#[derive(Debug, Parser)]
#[command(name = "pricedex-langpacks", about = "Prépare les cartes coréennes et chinoises de Pépite")]
struct Cli {
    /// Catalogue du jour
    #[arg(long)]
    catalog: PathBuf,
    /// Copie du catalogue libre PTCG-database ; sans elle, les cartes coréennes et taïwanaises sont celles de la veille
    #[arg(long)]
    source: PathBuf,
    /// Fichiers Cardmarket déjà téléchargés
    #[arg(long)]
    cardmarket_dir: Option<PathBuf>,
    /// Fichiers publiés la veille
    #[arg(long)]
    previous: Option<PathBuf>,
    /// Dossier à publier
    #[arg(long)]
    out: PathBuf,
}

fn pack_file(language: CardLanguage) -> &'static str {
    match language {
        CardLanguage::Kr => "pack-kr.json",
        CardLanguage::Tw => "pack-tw.json",
        _ => "pack-cn.json",
    }
}

fn read_json<T: DeserializeOwned>(path: &Path) -> Option<T> {
    serde_json::from_slice(&std::fs::read(path).ok()?).ok()
}

fn write_json(path: &Path, value: &impl Serialize) -> Result<(), String> {
    let json = serde_json::to_vec(value).map_err(|e| e.to_string())?;
    std::fs::write(path, json).map_err(|e| format!("{} : {e}", path.display()))
}

/// Un dixième de cartes en moins : c'est la source qui a un problème, pas le catalogue qui a changé.
fn shrinks(now: usize, before: usize) -> bool {
    now * 10 < before * 9
}

fn open_cards(source: &Path, dir: &str) -> Result<Vec<asian_cards::OpenCard>, String> {
    let cards = read_open_cards(&source.join(dir)).map_err(|e| format!("{dir} : {e}"))?;
    if cards.is_empty() {
        return Err(format!("{dir} : aucune carte"));
    }
    Ok(cards)
}

fn asian_packs(source: &Path, cards: &[Card], sets: &[CardSet]) -> Result<Vec<LanguagePack>, String> {
    let japanese = open_cards(source, "data_jp")?;
    let japan = Japan::new(cards, sets, &japanese);
    let mut packs = Vec::new();
    for (language, dir) in [(CardLanguage::Kr, "data_ko"), (CardLanguage::Tw, "data_tc")] {
        let result = asian_cards::build_pack(language, &open_cards(source, dir)?, &japan);
        let twins = result.pack.cards.iter().filter(|c| c.twin.is_some()).count();
        eprintln!("{} : {twins} cartes reliées à la version japonaise", language.as_str());
        for (code, name, count) in &result.unnamed_sets {
            eprintln!("  extension à nommer dans asian_sets.tsv : {code} ({count} cartes) {name}");
        }
        for (id, name) in &result.unnamed_cards {
            eprintln!("  carte à nommer dans asian_trainers.tsv : {id} {name}");
        }
        packs.push(result.pack);
    }
    Ok(packs)
}

async fn chinese_pack(dir: Option<&Path>, cards: &[Card]) -> Result<(LanguagePack, PriceFeed), String> {
    let http = reqwest::Client::builder()
        .user_agent(concat!("Pepite-langpacks/", env!("CARGO_PKG_VERSION")))
        .timeout(std::time::Duration::from_secs(120))
        .build()
        .map_err(|e| e.to_string())?;
    let guide: CmPriceGuide = load_or_fetch(&http, dir, "price_guide_6.json", CARDMARKET_PRICE_GUIDE_URL).await?;
    let sealed: CmProductList =
        load_or_fetch(&http, dir, "products_nonsingles_6.json", CARDMARKET_NONSINGLES_URL).await?;
    let singles: CmProductList = load_or_fetch(&http, dir, "products_singles_6.json", CARDMARKET_SINGLES_URL).await?;
    let translator = Translator::new(cards);
    let result = chinese_cards::build_pack(&singles.products, &sealed.products, &guide.price_guides, &translator);
    for (expansion, name, count) in &result.unnamed_sets {
        eprintln!("  extension à nommer dans chinese_sets.tsv : {expansion} ({count} cartes) {name}");
    }
    let feed = PriceFeed {
        version: PRICE_FEED_VERSION,
        generated_at: Utc::now(),
        source: "cardmarket".into(),
        language: Some(CardLanguage::Zh.as_str().to_string()),
        accuracy: None,
        entries: result.quotes,
    };
    Ok((result.pack, feed))
}

#[tokio::main]
async fn main() -> Result<(), Box<dyn std::error::Error>> {
    let cli = Cli::parse();
    std::fs::create_dir_all(&cli.out)?;
    let before = |file: &str| cli.previous.as_ref().map(|dir| dir.join(file));
    let db = PriceDexDb::open_file(&cli.catalog)?;
    let (cards, sets) = (db.list_all_cards(500_000)?, db.list_sets(None)?);

    let mut packs = asian_packs(&cli.source, &cards, &sets).unwrap_or_else(|e| {
        println!("::warning::Cartes coréennes et taïwanaises de la veille gardées : {e}");
        Vec::new()
    });
    let quoted = |feed: &PriceFeed| feed.entries.iter().filter(|e| e.cm_trend.is_some()).count();
    let yesterday: Option<PriceFeed> = before(CHINESE_PRICES).and_then(|path| read_json(&path));
    match chinese_pack(cli.cardmarket_dir.as_deref(), &cards).await {
        Ok((pack, feed)) => {
            packs.push(pack);
            let kept = yesterday.filter(|old| shrinks(quoted(&feed), quoted(old)));
            if kept.is_some() {
                println!("::warning::Cotes du chinois simplifié de la veille gardées : trop en manquent aujourd'hui");
            }
            write_json(&cli.out.join(CHINESE_PRICES), &kept.unwrap_or(feed))?;
        }
        Err(e) => {
            println!("::warning::Cartes en chinois simplifié de la veille gardées : {e}");
            if let Some(old) = yesterday {
                write_json(&cli.out.join(CHINESE_PRICES), &old)?;
            }
        }
    }

    let mut index = PackIndex { version: LANGUAGE_PACK_VERSION, packs: Vec::new() };
    for language in [CardLanguage::Kr, CardLanguage::Tw, CardLanguage::Zh] {
        let file = pack_file(language);
        let old: Option<LanguagePack> = before(file).and_then(|path| read_json(&path));
        let new = packs.iter().find(|p| p.language == language.as_str());
        let pack = match (new, &old) {
            (Some(new), Some(old)) if shrinks(new.cards.len(), old.cards.len()) => {
                let (now, then) = (new.cards.len(), old.cards.len());
                println!("::warning::{file} : {now} cartes au lieu de {then}, le fichier de la veille est gardé");
                old
            }
            (Some(new), _) => new,
            (None, Some(old)) => old,
            (None, None) => continue,
        };
        write_json(&cli.out.join(file), pack)?;
        let priced = language == CardLanguage::Zh && cli.out.join(CHINESE_PRICES).exists();
        index.packs.push(PackInfo {
            language: pack.language.clone(),
            revision: pack.revision.clone(),
            file: file.to_string(),
            prices: priced.then(|| CHINESE_PRICES.to_string()),
            sets: pack.sets.len() as u32,
            cards: pack.cards.len() as u32,
            sealed: pack.sealed.len() as u32,
        });
        println!("{file} : {} extensions, {} cartes, {} scellés", pack.sets.len(), pack.cards.len(), pack.sealed.len());
    }
    if index.packs.is_empty() {
        return Err("aucune langue à publier".into());
    }
    write_json(&cli.out.join("packs.json"), &index)?;
    // La licence MIT du catalogue libre demande que sa mention accompagne les données.
    std::fs::write(cli.out.join("LICENSE-PTCG-database.txt"), include_str!("../../data/LICENSE-PTCG-database.txt"))?;
    Ok(())
}
