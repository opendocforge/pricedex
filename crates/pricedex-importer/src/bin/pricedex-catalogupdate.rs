//! Prépare la mise à jour du catalogue que l'app télécharge (`catalog-update.json`) : tout ce qui a
//! changé depuis le catalogue livré avec elle, nouvelles extensions comprises.
//!
//! Exécuté chaque jour avant le flux de prix (`.github/workflows/prices.yml`) ; la mise à jour de la
//! veille sert de point de départ, seul le nouveau est donc téléchargé. Le catalogue `--catalog` est
//! mis à jour sur place : les nouvelles cartes sont cotées le jour même.
//!
//! Les images ne servent qu'à calculer l'empreinte lue par le scanner ; aucune n'est gardée.

use std::collections::{HashMap, HashSet};
use std::path::{Path, PathBuf};
use std::sync::Arc;
use std::time::Duration;

use chrono::{NaiveDate, Utc};
use clap::Parser;
use pricedex_db::catalog_update::{to_hex, CatalogUpdate};
use pricedex_db::feed::{PriceFeed, PriceFeedEntry};
use pricedex_db::PriceDexDb;
use pricedex_domain::SealedProduct;
use pricedex_importer::cardmarket_sealed::{match_sealed, quoted_products, LinkedCard, Markets};
use pricedex_importer::catalog_builder::{wrong_images, Builder, Group};
use pricedex_importer::download::load_or_fetch;
use pricedex_importer::market_sources::{
    CmPriceGuide, CmProductList, TcgcsvGroup, TcgcsvList, CARDMARKET_NONSINGLES_URL, CARDMARKET_PRICE_GUIDE_URL,
    CARDMARKET_SINGLES_URL, TCGCSV_API,
};
use pricedex_importer::tcgplayer_cards::{short_number, TcgProduct, POKEMON, POKEMON_JAPAN};
use pricedex_importer::{merge_tcgdex_set, TcgDexCardDetail, TcgDexClient, TcgDexSetDetail};
use pricedex_vision::{compute_dhash_from_flat_bytes, stored_signature, VisualIndex};
use tokio::sync::Semaphore;
use tokio::task::JoinSet;

#[derive(Debug, Parser)]
#[command(name = "pricedex-catalogupdate", about = "Prépare la mise à jour du catalogue Pépite")]
struct Cli {
    /// Catalogue SQLite, mis à jour sur place
    #[arg(long)]
    catalog: PathBuf,
    /// Mise à jour à publier
    #[arg(long, default_value = "catalog-update.json")]
    out: PathBuf,
    /// Fichier d'une ligne lu par l'app avant de télécharger quoi que ce soit : la révision
    #[arg(long)]
    revision_out: Option<PathBuf>,
    /// Mise à jour de la veille
    #[arg(long)]
    previous: Option<PathBuf>,
    /// Flux de prix de la veille : il relie déjà beaucoup de cartes à leur fiche TCGplayer
    #[arg(long)]
    previous_feed: Option<PathBuf>,
    /// Dossier des fichiers tcgcsv.com : lus s'ils y sont, sinon téléchargés et gardés
    #[arg(long)]
    tcgcsv_dir: Option<PathBuf>,
    /// Dossier des fichiers Cardmarket : lus s'ils y sont, sinon téléchargés et gardés
    #[arg(long)]
    cardmarket_dir: Option<PathBuf>,
    #[arg(long)]
    skip_tcgdex: bool,
    /// Images résumées au plus en une fois (0 : aucune)
    #[arg(long, default_value_t = 4000)]
    max_images: usize,
}

/// Extensions TCGdex laissées de côté : mêmes illustrations que des cartes déjà au catalogue
/// (tampon W, échantillons), que le scanner ne pourrait pas distinguer, ou vide (« jumbo » : les
/// cartes géantes viennent de TCGplayer, voir `loose_cards.rs`).
const SKIPPED_SETS: [&str; 4] = ["jumbo", "wp", "sp", "rc"];
/// Une extension bouge (traductions, images, secrètes) jusqu'à plusieurs mois après sa sortie.
const RECENT_DAYS: i64 = 180;

async fn tcgplayer_groups(client: &reqwest::Client, dir: Option<PathBuf>, category: u32) -> Result<Vec<Group>, String> {
    let url = format!("{TCGCSV_API}/{category}/groups");
    let list: TcgcsvList<TcgcsvGroup> =
        load_or_fetch(client, dir.as_deref(), &format!("groups-{category}.json"), &url).await?;
    let slots = Arc::new(Semaphore::new(4));
    let mut tasks = JoinSet::new();
    for info in list.results {
        let (client, slots, dir) = (client.clone(), slots.clone(), dir.clone());
        tasks.spawn(async move {
            let _slot = slots.acquire_owned().await.ok()?;
            let id = info.group_id;
            let url = format!("{TCGCSV_API}/{category}/{id}/products");
            let file = format!("products-{id}.json");
            match load_or_fetch::<TcgcsvList<TcgProduct>>(&client, dir.as_deref(), &file, &url).await {
                Ok(products) => Some(Group { info, products: products.results }),
                Err(e) => {
                    eprintln!("⚠ tcgcsv {e}");
                    None
                }
            }
        });
    }
    let total = tasks.len();
    let mut groups = Vec::new();
    while let Some(done) = tasks.join_next().await {
        groups.extend(done.ok().flatten());
    }
    // L'ordre d'arrivée varie : le résultat, lui, ne doit dépendre que du contenu.
    groups.sort_by_key(|g| g.info.group_id);
    if groups.len() * 10 < total * 9 {
        return Err(format!("tcgcsv : {} groupes lus sur {total}", groups.len()));
    }
    Ok(groups)
}

/// Extensions FR et EN de TCGdex : les nouvelles, les récentes, et celles qui ont plus de cartes que
/// nous.
async fn read_tcgdex(builder: &mut Builder, client: &TcgDexClient) -> Result<(), String> {
    let explain = |e: pricedex_importer::ImporterError| format!("TCGdex : {e}");
    let french = client.list_sets("fr").await.map_err(explain)?;
    let english = client.list_sets("en").await.map_err(explain)?;
    let mut counts: HashMap<&str, usize> = HashMap::new();
    for c in builder.cards.values() {
        *counts.entry(c.set_id.as_str()).or_default() += 1;
    }
    let today = Utc::now().date_naive();
    let recent = |d: Option<NaiveDate>| d.is_none_or(|d| (today - d).num_days() < RECENT_DAYS);
    let mut wanted: Vec<String> = Vec::new();
    for brief in french.iter().chain(&english) {
        if SKIPPED_SETS.contains(&brief.id.as_str()) || wanted.contains(&brief.id) {
            continue;
        }
        let ours = format!("pkmn-{}", brief.id);
        let total = brief.card_count.as_ref().map_or(0, |c| c.total) as usize;
        let known = builder.sets.get(&ours);
        if known.is_none_or(|s| recent(s.release_date)) || total > counts.get(ours.as_str()).copied().unwrap_or(0) {
            wanted.push(brief.id.clone());
        }
    }
    eprintln!("TCGdex : {} extensions à relire", wanted.len());
    for id in wanted {
        let fr = client.get_set("fr", &id).await.ok();
        let en = client.get_set("en", &id).await.ok();
        let Some(base) = fr.as_ref().or(en.as_ref()) else { continue };
        let details = card_details(builder, client, fr.as_ref(), en.as_ref()).await;
        let (set, cards) = merge_tcgdex_set(base, en.as_ref(), &HashMap::new(), &details);
        builder.read_tcgdex_set(set, cards);
    }
    Ok(())
}

/// Rareté, illustrateur et espèce des cartes nouvelles, en français de préférence.
async fn card_details(
    builder: &Builder,
    client: &TcgDexClient,
    fr: Option<&TcgDexSetDetail>,
    en: Option<&TcgDexSetDetail>,
) -> HashMap<String, TcgDexCardDetail> {
    let in_french: HashSet<&str> = fr.iter().flat_map(|s| &s.cards).map(|c| c.id.as_str()).collect();
    let mut details = HashMap::new();
    for card in fr.iter().chain(en.iter()).flat_map(|s| &s.cards) {
        if details.contains_key(&card.id) || !builder.wants_details(&format!("pkmn-{}", card.id)) {
            continue;
        }
        let lang = if in_french.contains(card.id.as_str()) { "fr" } else { "en" };
        if let Ok(detail) = client.get_card(lang, &card.id).await {
            details.insert(card.id.clone(), detail);
        }
        tokio::time::sleep(Duration::from_millis(30)).await;
    }
    details
}

/// Noms japonais des nouvelles extensions japonaises, par TCGdex quand il les a.
async fn read_japanese_names(builder: &mut Builder, client: &TcgDexClient) {
    let wanted = builder.sets_without_japanese_names();
    if wanted.is_empty() {
        return;
    }
    let Ok(theirs) = client.list_sets("ja").await else { return };
    for (set_id, code) in wanted {
        let Some(found) = theirs.iter().find(|s| s.id.eq_ignore_ascii_case(&code)) else { continue };
        let Ok(detail) = client.get_set("ja", &found.id).await else { continue };
        let names = detail.cards.into_iter().map(|c| (short_number(&c.local_id), c.name)).collect();
        builder.put_japanese_names(&set_id, &names);
    }
}

/// Scellés que Cardmarket vend et que TCGplayer n'a pas. `links` : fiches Cardmarket et TCGplayer des
/// cartes, d'après le flux de la veille.
async fn read_cardmarket_sealed(
    builder: &mut Builder,
    client: &reqwest::Client,
    dir: Option<&Path>,
    known: &[SealedProduct],
    groups: &[&Group],
    links: &[PriceFeedEntry],
) -> Result<(), String> {
    let guide: CmPriceGuide = load_or_fetch(client, dir, "price_guide_6.json", CARDMARKET_PRICE_GUIDE_URL).await?;
    let sealed: CmProductList =
        load_or_fetch(client, dir, "products_nonsingles_6.json", CARDMARKET_NONSINGLES_URL).await?;
    let singles: CmProductList = load_or_fetch(client, dir, "products_singles_6.json", CARDMARKET_SINGLES_URL).await?;
    let refs = builder.sealed_refs(known);
    let cards = links.iter().filter_map(|e| {
        Some(LinkedCard {
            set_id: builder.cards.get(&e.catalog_id)?.set_id.as_str(),
            cardmarket: e.cm_product_id?,
            tcgplayer: e.tcgplayer_id,
        })
    });
    let found = match_sealed(&Markets {
        sealed: &refs,
        products: &sealed.products,
        singles: &singles.products,
        cards: cards.collect(),
        set_names: builder.sets.values().map(|s| (s.id.as_str(), s.name_en.as_str())).collect(),
        group_of: groups.iter().flat_map(|g| g.products.iter().map(|p| (p.product_id, g.info.group_id))).collect(),
        group_names: groups.iter().map(|g| (g.info.group_id, g.info.name.as_str())).collect(),
        quoted: quoted_products(&guide),
    });
    eprintln!(
        "Cardmarket : {} scellés reliés, {} douteux, {} propres à Cardmarket",
        found.links.len(),
        found.unsure,
        found.missing.len()
    );
    builder.add_cardmarket_sealed(&found, Utc::now().date_naive());
    Ok(())
}

/// Résume l'image de chaque carte que le scanner ne connaît pas encore.
async fn read_images(builder: &mut Builder, max: usize) {
    let index = VisualIndex::embedded();
    let mut missing = builder.without_signature(|id| index.position(id).is_some());
    let total = missing.len();
    missing.truncate(max);
    let Ok(client) =
        reqwest::Client::builder().user_agent("catalog-visual-index/1").timeout(Duration::from_secs(15)).build()
    else {
        return;
    };
    let slots = Arc::new(Semaphore::new(5));
    let mut tasks = JoinSet::new();
    for (id, url) in missing {
        let (client, slots) = (client.clone(), slots.clone());
        tasks.spawn(async move {
            let _slot = slots.acquire_owned().await.ok()?;
            tokio::time::sleep(Duration::from_millis(60)).await;
            let answer = client.get(url.replace("/high.webp", "/low.webp")).send().await.ok()?;
            let bytes = answer.error_for_status().ok()?.bytes().await.ok()?;
            let picture = image::load_from_memory(&bytes).ok()?;
            let signature = to_hex(&stored_signature(&index.signature_of(&picture)));
            Some((id, signature, compute_dhash_from_flat_bytes(&bytes).ok().map(|h| format!("{h:016x}"))))
        });
    }
    let mut read = 0;
    while let Some(done) = tasks.join_next().await {
        if let Ok(Some((id, signature, hash))) = done {
            builder.put_signature(&id, signature, hash);
            read += 1;
        }
    }
    eprintln!("Scanner : {read} empreintes calculées sur {total} cartes sans empreinte");
}

#[tokio::main]
async fn main() -> Result<(), Box<dyn std::error::Error>> {
    let cli = Cli::parse();
    let db = PriceDexDb::open_file(&cli.catalog)?;
    let previous: CatalogUpdate = match &cli.previous {
        Some(path) => match std::fs::read_to_string(path) {
            Ok(text) if !text.trim().is_empty() => serde_json::from_str(&text)?,
            _ => CatalogUpdate::default(),
        },
        None => CatalogUpdate::default(),
    };
    let shipped = db.list_sealed_products()?;
    if !previous.revision.is_empty() {
        db.apply_catalog_update(&previous)?;
    }
    let links: Vec<PriceFeedEntry> = cli
        .previous_feed
        .as_ref()
        .and_then(|p| std::fs::read_to_string(p).ok())
        .and_then(|text| serde_json::from_str::<PriceFeed>(&text).ok())
        .map(|feed| feed.entries)
        .unwrap_or_default();
    let mut products: HashMap<String, i64> =
        links.iter().filter_map(|e| Some((e.catalog_id.clone(), e.tcgplayer_id?))).collect();
    // Reliées à leur fiche par une image fautive.
    for [id, ..] in wrong_images() {
        products.remove(id);
    }
    // Un scellé peut quitter la liste pour rejoindre une carte ou la fiche TCGplayer du même produit.
    let count = |u: &CatalogUpdate| {
        [u.sets.len(), u.cards.len(), u.merged_cards.len(), u.sealed.len() + u.moved_sealed.len()]
    };
    let before = count(&previous);
    let known = db.list_sealed_products()?;
    let mut builder = Builder::new(
        db.list_sets(None)?,
        db.list_all_cards(500_000)?,
        known.iter().map(|s| s.id.clone()).collect(),
        previous,
    );
    builder.fix_images();

    let http = reqwest::Client::builder()
        .user_agent("catalog-update/1 (daily, free companion app)")
        .timeout(Duration::from_secs(40))
        .build()?;
    let japan = tcgplayer_groups(&http, cli.tcgcsv_dir.clone(), POKEMON_JAPAN).await?;
    let world = tcgplayer_groups(&http, cli.tcgcsv_dir.clone(), POKEMON).await?;
    if !cli.skip_tcgdex {
        let tcgdex = TcgDexClient::default();
        // TCGdex en panne : les cartes japonaises et les scellés avancent quand même.
        if let Err(e) = read_tcgdex(&mut builder, &tcgdex).await {
            eprintln!("⚠ {e}");
        }
        builder.read_tcgplayer(&japan, &world, &products);
        read_japanese_names(&mut builder, &tcgdex).await;
    } else {
        builder.read_tcgplayer(&japan, &world, &products);
    }
    builder.correct_sealed(&shipped);
    let groups: Vec<&Group> = japan.iter().chain(&world).collect();
    // Cardmarket en panne : les nouveaux scellés attendront demain.
    if let Err(e) =
        read_cardmarket_sealed(&mut builder, &http, cli.cardmarket_dir.as_deref(), &known, &groups, &links).await
    {
        eprintln!("⚠ Cardmarket : {e}");
    }
    if cli.max_images > 0 {
        read_images(&mut builder, cli.max_images).await;
    }

    let update = builder.finish();
    // Une mise à jour est cumulative : elle ne peut que grandir. Sinon, une source a déraillé.
    let after = count(&update);
    if after.iter().zip(&before).any(|(now, then)| now * 10 < then * 9) {
        return Err(format!("mise à jour plus petite que la veille : {before:?} → {after:?}").into());
    }
    let stats = db.apply_catalog_update(&update)?;
    if let Some(dir) = cli.out.parent().filter(|d| !d.as_os_str().is_empty()) {
        std::fs::create_dir_all(dir)?;
    }
    std::fs::write(&cli.out, serde_json::to_string(&update)?)?;
    if let Some(path) = &cli.revision_out {
        std::fs::write(path, serde_json::json!({ "v": update.version, "revision": update.revision }).to_string())?;
    }
    eprintln!(
        "Catalogue {} : {} extensions et {} cartes changées, {} raretés, {} scellés, {} doublons retirés ({stats:?})",
        update.revision,
        after[0],
        after[1],
        update.rarities.values().map(Vec::len).sum::<usize>(),
        update.sealed.len(),
        after[2],
    );
    Ok(())
}
