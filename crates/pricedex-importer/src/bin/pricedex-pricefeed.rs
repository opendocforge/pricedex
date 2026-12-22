//! Génère chaque jour le flux de prix `prices.json`, l'historique des cotes et les tendances.
//!
//! Sources, toutes publiques et gratuites :
//! - TCGdex : cotes Cardmarket et TCGplayer de chaque carte, identifiants des produits ;
//! - Cardmarket (fichiers publics) : cotes des scellés, et des cartes que TCGdex ne cote pas
//!   (japonaises, anciennes extensions, promos), au prix affiché sur Cardmarket ;
//! - pokemontcg.io : identifiants dont la redirection ouvre la fiche exacte sur Cardmarket ;
//! - tcgcsv.com : prix TCGplayer (marché américain) des cartes et scellés absents de Cardmarket.
//!
//! Exécuté par GitHub Actions (`.github/workflows/prices.yml`) ; le résultat est publié sur la
//! branche `price-feed` et téléchargé par l'app.
//!
//! Usage : `pricedex-pricefeed --catalog pricedex-catalog.db --out feed/prices.json \
//!          --history-dir feed/history --trends-out feed/trends.json`

use std::collections::{BTreeMap, HashMap, HashSet};
use std::path::{Path, PathBuf};
use std::sync::Arc;
use std::time::Duration;

use chrono::Utc;
use clap::Parser;
use pricedex_db::feed::{
    outlier_correction, usd_to_eur_cents, PriceFeed, PriceFeedEntry, PRICE_FEED_VERSION,
};
use pricedex_db::market::{
    compute_trends, history_bucket, sealed_tcgplayer_id, DayValue, HistoryFile, TrendCandidate,
    TrendFamily,
};
use pricedex_db::PriceDexDb;
use pricedex_domain::{Card, CardFinish, CardSet, ItemKind, SealedCategory, SealedProduct};
use pricedex_importer::card_match::{
    align, base_cards, clear_match, comparable_name, known_expansions, known_products, mirror_cards, Expansions, OpenCard,
};
use pricedex_importer::download::{get_json, load_or_fetch};
use pricedex_importer::market_sources::{
    is_digital_only_set, map_sets_to_ptcg, match_sealed_to_cardmarket, ptcg_number,
    resolve_card_products, CardRef, CmPriceEntry, CmPriceGuide, CmProductList, PtcgCard, PtcgList,
    PtcgSet, SealedRef, SetRef, TcgcsvGroup, TcgcsvList, TcgcsvPrice, CARDMARKET_NONSINGLES_URL,
    CARDMARKET_PRICE_GUIDE_URL, CARDMARKET_SINGLES_URL, PTCG_API, TCGCSV_API, TCGCSV_CATEGORIES,
};
use pricedex_importer::tcgplayer_cards::{
    card_market_cents, catalog_product_id, group_for_set, product_for_card, PricesByProduct,
    TcgProduct, POKEMON, POKEMON_JAPAN,
};
use pricedex_importer::versions::{GroupVersions, FIRST_EDITION_GROUPS};
use serde::Deserialize;
use tokio::sync::Semaphore;
use tokio::task::JoinSet;

#[derive(Debug, Parser)]
#[command(name = "pricedex-pricefeed", about = "Génère le flux de prix quotidien Pépite")]
struct Cli {
    /// Snapshot SQLite du catalogue (cartes et scellés à coter)
    #[arg(long)]
    catalog: PathBuf,
    /// Fichier JSON de sortie
    #[arg(long, default_value = "prices.json")]
    out: PathBuf,
    /// Requêtes TCGdex simultanées (rester raisonnable avec l'API gratuite)
    #[arg(long, default_value_t = 8)]
    concurrency: usize,
    /// Dossier de l'historique quotidien (lu, complété du jour, puis réécrit)
    #[arg(long)]
    history_dir: Option<PathBuf>,
    /// Fichier des tendances du marché
    #[arg(long)]
    trends_out: Option<PathBuf>,
    /// Cache des identifiants pokemontcg.io (lu, puis réécrit)
    #[arg(long)]
    ptcg_cache: Option<PathBuf>,
    /// Dossier des fichiers Cardmarket : lus s'ils y sont, sinon téléchargés et gardés
    #[arg(long)]
    cardmarket_dir: Option<PathBuf>,
    /// Flux de la veille : une carte qui change de fiche Cardmarket repart d'un historique vide
    #[arg(long)]
    previous_feed: Option<PathBuf>,
    /// Reprendre les cotes des cartes d'un flux déjà généré au lieu de TCGdex (essais)
    #[arg(long)]
    cards_from: Option<PathBuf>,
    /// Dossier des fichiers tcgcsv.com : lus s'ils y sont, sinon téléchargés et gardés
    #[arg(long)]
    tcgcsv_dir: Option<PathBuf>,
    #[arg(long)]
    skip_tcgdex: bool,
    #[arg(long)]
    skip_ptcg: bool,
    #[arg(long)]
    skip_tcgcsv: bool,
}

// ---------------------------------------------------------------------------------------------
// TCGdex
// ---------------------------------------------------------------------------------------------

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
    #[serde(rename = "idProduct", default)]
    id_product: Option<i64>,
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
    #[serde(rename = "avg1-holo", default)]
    avg1_holo: Option<f64>,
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
    #[serde(rename = "productId", default)]
    product_id: Option<i64>,
    #[serde(rename = "marketPrice", default)]
    market_price: Option<f64>,
}

fn cents(v: Option<f64>) -> Option<i64> {
    v.filter(|x| x.is_finite() && *x > 0.0)
        .map(|x| (x * 100.0).round() as i64)
}

/// Reporte les prix Cardmarket d'une carte (TCGdex ou guide des prix, mêmes colonnes).
/// Vrai si Cardmarket a vu au moins une vente (une tendance ou une moyenne, pas la seule annonce la
/// moins chère).
fn was_sold(cm: &CmPriceEntry) -> bool {
    [cm.trend, cm.avg1, cm.avg7, cm.avg30, cm.trend_holo, cm.avg1_holo, cm.avg7_holo, cm.avg30_holo]
        .into_iter()
        .any(|v| cents(v).is_some())
}

fn set_cardmarket_prices(e: &mut PriceFeedEntry, cm: &CmPriceEntry) {
    // Cartes uniquement holo : seuls les champs *-holo sont renseignés.
    e.cm_low = cents(cm.low).or(cents(cm.low_holo));
    e.cm_trend = cents(cm.trend).or(cents(cm.trend_holo));
    e.cm_avg1 = cents(cm.avg1).or(cents(cm.avg1_holo));
    e.cm_avg7 = cents(cm.avg7).or(cents(cm.avg7_holo));
    e.cm_avg30 = cents(cm.avg30).or(cents(cm.avg30_holo));
    // Carte qui existe en normale et en reverse : les champs *-holo sont ceux de la reverse
    // (colonnes « Reverse Holo » du guide des prix Cardmarket). Une cote reverse aberrante est
    // écartée : l'app affiche alors son estimation habituelle, marquée « ≈ ».
    e.cm_reverse_trend = cents(cm.trend_holo).filter(|rev| {
        let witnesses = [cents(cm.avg7_holo), cents(cm.avg30_holo)];
        cents(cm.trend).is_some() && outlier_correction(*rev, &witnesses).is_none()
    });
}

fn to_entry(catalog_id: String, pricing: Pricing) -> Option<PriceFeedEntry> {
    let mut e = PriceFeedEntry {
        catalog_id,
        ..Default::default()
    };
    if let Some(cm) = pricing.cardmarket {
        if let Some(id) = cm.id_product.filter(|id| *id > 0) {
            e.cm_product_id = Some(id);
        }
        set_cardmarket_prices(
            &mut e,
            &CmPriceEntry {
                id_product: cm.id_product.unwrap_or(0),
                id_category: 0,
                avg: None,
                low: cm.low,
                trend: cm.trend,
                avg1: cm.avg1,
                avg7: cm.avg7,
                avg30: cm.avg30,
                low_holo: cm.low_holo,
                trend_holo: cm.trend_holo,
                avg1_holo: cm.avg1_holo,
                avg7_holo: cm.avg7_holo,
                avg30_holo: cm.avg30_holo,
            },
        );
    }
    if let Some(tp) = pricing.tcgplayer {
        let variants: Vec<TcgVariant> = [tp.holofoil, tp.normal, tp.reverse]
            .into_iter()
            .flatten()
            .collect();
        e.tp_market_usd = variants.iter().find_map(|v| cents(v.market_price));
        e.tcgplayer_id = variants
            .iter()
            .find_map(|v| v.product_id.filter(|id| *id > 0));
    }
    (e.reference_eur_cents().is_some() || e.tp_market_usd.is_some()).then_some(e)
}

async fn fetch_tcgdex(client: &reqwest::Client, catalog_id: &str) -> Option<Pricing> {
    let tcgdex_id = catalog_id.strip_prefix("pkmn-")?;
    let url = format!("https://api.tcgdex.net/v2/fr/cards/{tcgdex_id}");
    for attempt in 0..3 {
        match client.get(&url).send().await {
            Ok(resp) if resp.status().is_success() => {
                return resp.json::<CardWrapper>().await.ok()?.pricing;
            }
            Ok(resp) if resp.status().as_u16() == 404 => return None,
            _ => tokio::time::sleep(Duration::from_millis(500 * (attempt + 1))).await,
        }
    }
    None
}

async fn tcgdex_entries(
    client: &reqwest::Client,
    ids: Vec<String>,
    concurrency: usize,
) -> Vec<PriceFeedEntry> {
    let sem = Arc::new(Semaphore::new(concurrency.max(1)));
    let mut set = JoinSet::new();
    for id in ids {
        let client = client.clone();
        let sem = sem.clone();
        set.spawn(async move {
            let _permit = sem.acquire_owned().await.ok()?;
            let pricing = fetch_tcgdex(&client, &id).await?;
            to_entry(id, pricing)
        });
    }
    let mut entries = Vec::new();
    while let Some(res) = set.join_next().await {
        if let Ok(Some(e)) = res {
            entries.push(e);
        }
    }
    entries
}

// ---------------------------------------------------------------------------------------------
// Scellés : Cardmarket puis TCGplayer
// ---------------------------------------------------------------------------------------------

fn cardmarket_sealed(
    sealed: &[SealedProduct],
    products: &CmProductList,
    guide: &CmPriceGuide,
) -> Vec<PriceFeedEntry> {
    eprintln!(
        "Cardmarket : guide du {} ({} prix), {} scellés",
        guide.created_at.as_deref().unwrap_or("?"),
        guide.price_guides.len(),
        products.products.len()
    );
    let refs: Vec<SealedRef> = sealed
        .iter()
        .filter(|s| s.id.starts_with("pkmn-sealed-"))
        .map(|s| SealedRef {
            id: s.id.clone(),
            name_en: s.name_en.clone(),
            category: s.category.as_str().to_string(),
        })
        .collect();
    let matches = match_sealed_to_cardmarket(&refs, &products.products);
    let prices: HashMap<i64, _> = guide
        .price_guides
        .iter()
        .map(|p| (p.id_product, p))
        .collect();
    let names: HashMap<i64, &str> = products
        .products
        .iter()
        .map(|p| (p.id_product, p.name.as_str()))
        .collect();
    let mut out = Vec::new();
    for (catalog_id, id_product) in matches {
        let price = prices.get(&id_product);
        out.push(PriceFeedEntry {
            catalog_id,
            cm_trend: price.and_then(|p| cents(p.trend)),
            cm_low: price.and_then(|p| cents(p.low)),
            cm_avg1: price.and_then(|p| cents(p.avg1)),
            cm_avg7: price.and_then(|p| cents(p.avg7)),
            cm_avg30: price.and_then(|p| cents(p.avg30)),
            cm_product_id: Some(id_product),
            cm_name: names.get(&id_product).map(|n| n.to_string()),
            ..Default::default()
        });
    }
    out
}

/// Rend à chaque carte la bonne fiche Cardmarket quand plusieurs portent le même nom, et reprend
/// les prix de cette fiche dans le guide. Rend le nombre de cartes corrigées.
fn fix_card_products(
    entries: &mut [PriceFeedEntry],
    cards: &HashMap<&str, &Card>,
    products: &CmProductList,
    guide: &CmPriceGuide,
) -> usize {
    let refs: Vec<CardRef> = entries
        .iter()
        .filter_map(|e| {
            let card = cards.get(e.catalog_id.as_str())?;
            Some(CardRef {
                id: e.catalog_id.clone(),
                set_id: card.set_id.clone(),
                number: card.number.clone(),
                cm_product_id: e.cm_product_id?,
            })
        })
        .collect();
    let prices: HashMap<i64, &CmPriceEntry> =
        guide.price_guides.iter().map(|p| (p.id_product, p)).collect();
    let usd: HashMap<&str, i64> = entries
        .iter()
        .filter_map(|e| Some((e.catalog_id.as_str(), e.tp_market_usd?)))
        .collect();
    // Écart (en facteur) entre la cote d'une fiche et le prix TCGplayer de la carte.
    let gap = |card: &CardRef, product: i64| -> Option<f64> {
        let eur = usd_to_eur_cents(*usd.get(card.id.as_str())?).max(1) as f64;
        let mut e = PriceFeedEntry::default();
        set_cardmarket_prices(&mut e, prices.get(&product)?);
        e.tp_market_usd = None;
        let (cote, _) = e.reference()?;
        Some((cote.max(1) as f64 / eur).ln().abs())
    };
    let fixes = resolve_card_products(&refs, &products.products, |card, product| {
        matches!((gap(card, card.cm_product_id), gap(card, product)), (Some(old), Some(new)) if new < old)
    });
    let mut changed = 0;
    for e in entries {
        let Some(product) = fixes.get(&e.catalog_id) else { continue };
        // Fiche sans aucun prix dans le guide : on garde l'ancienne plutôt que de perdre la cote.
        let Some(price) = prices.get(product) else { continue };
        e.cm_product_id = Some(*product);
        set_cardmarket_prices(e, price);
        changed += 1;
    }
    changed
}

/// Relevé TCGplayer du jour (copie publique tcgcsv.com).
#[derive(Default)]
struct UsMarket {
    prices: PricesByProduct,
    /// Groupe TCGplayer → ses produits.
    products: HashMap<u64, Vec<TcgProduct>>,
    /// Extension du catalogue → son groupe TCGplayer.
    group_of_set: HashMap<String, u64>,
}

/// Catégorie TCGplayer d'une extension du catalogue.
fn tcg_category(set_id: &str) -> u32 {
    if set_id.starts_with("pkmn-jp-") {
        POKEMON_JAPAN
    } else {
        POKEMON
    }
}

impl UsMarket {
    /// Produits du groupe d'une extension.
    fn products_of(&self, set_id: &str) -> &[TcgProduct] {
        self.group_of_set.get(set_id).and_then(|g| self.products.get(g)).map_or(&[], Vec::as_slice)
    }

    /// Fiche d'une carte : celle de TCGdex ou du catalogue, sinon même numéro et même nom dans le
    /// groupe de l'extension.
    fn product_id(&self, card: &Card, known: Option<i64>) -> Option<i64> {
        known
            .or_else(|| catalog_product_id(&card.id, &card.set_id, card.image_url.as_deref()))
            .or_else(|| Some(product_for_card(&card.number, &card.name_en, self.products_of(&card.set_id))?.product_id))
    }
}

/// Télécharge les prix de tous les groupes, et la liste des produits des groupes Pokémon. tcgcsv.com
/// demande une copie par jour au plus et des requêtes espacées : quelques-unes à la fois, une pause après
/// chacune (voir `load_or_fetch`).
async fn us_market(
    client: &reqwest::Client,
    dir: Option<&Path>,
    sets: &[CardSet],
    cards: &[Card],
    entries: &[PriceFeedEntry],
) -> UsMarket {
    let sem = Arc::new(Semaphore::new(4));
    let mut groups: Vec<(u32, u64, String)> = Vec::new();
    for category in TCGCSV_CATEGORIES {
        let url = format!("{TCGCSV_API}/{category}/groups");
        let list: Result<TcgcsvList<TcgcsvGroup>, String> =
            load_or_fetch(client, dir, &format!("groups-{category}.json"), &url).await;
        match list {
            Ok(g) => groups.extend(g.results.into_iter().map(|g| (category, g.group_id, g.name))),
            Err(e) => eprintln!("⚠ tcgcsv {e}"),
        }
    }
    let mut price_lists = JoinSet::new();
    let mut product_lists = JoinSet::new();
    for (category, group, _) in &groups {
        let (group, url) = (*group, format!("{TCGCSV_API}/{category}/{group}"));
        let (c, s, d, u) = (client.clone(), sem.clone(), dir.map(Path::to_path_buf), url.clone());
        price_lists.spawn(async move {
            let _permit = s.acquire_owned().await.ok()?;
            let (file, url) = (format!("prices-{group}.json"), format!("{u}/prices"));
            let list = load_or_fetch::<TcgcsvList<TcgcsvPrice>>(&c, d.as_deref(), &file, &url).await;
            Some((group, list.ok()?.results))
        });
        if ![POKEMON, POKEMON_JAPAN].contains(category) {
            continue;
        }
        let (c, s, d) = (client.clone(), sem.clone(), dir.map(Path::to_path_buf));
        product_lists.spawn(async move {
            let _permit = s.acquire_owned().await.ok()?;
            let (file, url) = (format!("products-{group}.json"), format!("{url}/products"));
            let list = load_or_fetch::<TcgcsvList<TcgProduct>>(&c, d.as_deref(), &file, &url).await;
            Some((group, list.ok()?.results))
        });
    }
    let mut out = UsMarket::default();
    while let Some(res) = price_lists.join_next().await {
        let Ok(Some((_, prices))) = res else { continue };
        for p in prices {
            out.prices.entry(p.product_id).or_default().push(p);
        }
    }
    let mut group_of: HashMap<i64, u64> = HashMap::new();
    while let Some(res) = product_lists.join_next().await {
        let Ok(Some((group, products))) = res else { continue };
        group_of.extend(products.iter().map(|p| (p.product_id, group)));
        out.products.insert(group, products);
    }

    // Groupe d'une extension : celui de la plupart de ses cartes déjà reliées, sinon par son nom.
    let linked: HashMap<&str, i64> =
        entries.iter().filter_map(|e| Some((e.catalog_id.as_str(), e.tcgplayer_id?))).collect();
    let mut votes: HashMap<&str, BTreeMap<u64, usize>> = HashMap::new();
    for c in cards {
        let product = catalog_product_id(&c.id, &c.set_id, c.image_url.as_deref())
            .or_else(|| linked.get(c.id.as_str()).copied());
        if let Some(group) = product.and_then(|p| group_of.get(&p)) {
            *votes.entry(c.set_id.as_str()).or_default().entry(*group).or_default() += 1;
        }
    }
    for s in sets {
        let category = tcg_category(&s.id);
        let named = || {
            let names = groups.iter().filter(|(c, _, _)| *c == category).map(|(_, g, n)| (*g, n.as_str()));
            group_for_set(&s.id, &s.name_en, names)
        };
        let voted = votes.get(s.id.as_str()).and_then(|v| v.iter().max_by_key(|(_, n)| **n)).map(|(g, _)| *g);
        // Une carte ou deux ne décident pas pour l'extension quand un groupe porte son nom.
        let few = votes.get(s.id.as_str()).is_some_and(|v| v.values().sum::<usize>() < 3);
        let group = if few { named().or(voted) } else { voted.or_else(named) };
        if let Some(group) = group {
            out.group_of_set.insert(s.id.clone(), group);
        }
    }
    out
}

/// Note les versions imprimées de chaque carte (reverse, 1re édition, Poké Ball…) et leur prix américain.
/// Renvoie le nombre de cartes en plusieurs versions.
fn add_versions(entries: &mut [PriceFeedEntry], cards: &[Card], market: &UsMarket) -> usize {
    let by_id: HashMap<&str, &Card> = cards.iter().map(|c| (c.id.as_str(), c)).collect();
    let groups: HashMap<u64, GroupVersions> =
        market.products.iter().map(|(g, products)| (*g, GroupVersions::new(products))).collect();
    let product: HashMap<i64, (u64, &TcgProduct)> = market
        .products
        .iter()
        .flat_map(|(g, products)| products.iter().map(|p| (p.product_id, (*g, p))))
        .collect();
    for e in entries.iter_mut() {
        if let Some(card) = by_id.get(e.catalog_id.as_str()) {
            e.tcgplayer_id = market.product_id(card, e.tcgplayer_id);
        }
    }
    let own: HashSet<i64> = entries.iter().filter_map(|e| e.tcgplayer_id).collect();
    let mut several = 0;
    for e in entries.iter_mut() {
        let Some(card) = by_id.get(e.catalog_id.as_str()) else { continue };
        let Some((group, p)) = e.tcgplayer_id.and_then(|id| product.get(&id)) else { continue };
        let mut versions = groups[group].of(p, card.default_finish, &market.prices, &own);
        let apart = FIRST_EDITION_GROUPS.iter().find(|(set, _)| *set == card.set_id);
        if let Some(first) = apart.and_then(|(_, g)| groups.get(g)?.first_edition(p, &market.prices)) {
            versions.insert(CardFinish::FirstEdition, first);
        }
        several += usize::from(!versions.is_empty());
        // Cardmarket a une colonne « reverse » pour toutes les cartes, même celles du Set de Base.
        if !versions.contains_key(&CardFinish::ReverseHolo) {
            e.cm_reverse_trend = None;
        }
        e.versions = Some(versions.into_iter().map(|(f, cents)| (f.as_str().to_string(), cents)).collect());
        if e.tp_market_usd.is_none() {
            let prices = market.prices.get(&p.product_id);
            e.tp_market_usd = prices.and_then(|l| card_market_cents(l, card.default_finish != CardFinish::Normal));
        }
    }
    several
}

/// Prix américain des scellés : celui des ventes, sinon des annonces pour ceux qui ne sont pas dans
/// `quoted` (déjà cotés sur Cardmarket).
fn tcgplayer_sealed(sealed: &[SealedProduct], quoted: &HashSet<&str>, market: &UsMarket) -> HashMap<String, i64> {
    sealed
        .iter()
        .filter_map(|s| {
            let prices = market.prices.get(&sealed_tcgplayer_id(&s.id)?)?;
            let asked = || prices.iter().filter(|_| !quoted.contains(s.id.as_str())).find_map(TcgcsvPrice::asked_cents);
            Some((s.id.clone(), prices.iter().find_map(TcgcsvPrice::sold_cents).or_else(asked)?))
        })
        .collect()
}

// ---------------------------------------------------------------------------------------------
// Cartes que TCGdex ne cote pas
// ---------------------------------------------------------------------------------------------

/// Extensions qui ont des cartes à rattacher nous-mêmes : celles du fichier relu à la main, et
/// celles que TCGdex ne cote pas du tout.
fn open_sets<'a>(sets: &'a [CardSet], cards: &[Card], entries: &[PriceFeedEntry]) -> Vec<&'a CardSet> {
    let known = known_expansions();
    let priced: HashSet<&str> = entries
        .iter()
        .filter(|e| e.reference_eur_cents().is_some())
        .map(|e| e.catalog_id.as_str())
        .collect();
    let covered: HashSet<&str> = cards
        .iter()
        .filter(|c| priced.contains(c.id.as_str()))
        .map(|c| c.set_id.as_str())
        .collect();
    sets.iter()
        .filter(|s| s.id.starts_with("pkmn-") && !is_digital_only_set(&s.id))
        .filter(|s| known.contains_key(s.id.as_str()) || !covered.contains(s.id.as_str()))
        .collect()
}

#[derive(Debug, Default)]
struct AddedCards {
    /// Cartes cotées sur Cardmarket.
    euros: usize,
    /// Cartes qui n'ont qu'un prix américain.
    dollars: usize,
    /// Cartes que TCGdex rattachait à la fiche d'une autre extension.
    moved: usize,
}

/// Cote les cartes de `open` : la fiche Cardmarket trouvée par le nom et la place dans l'extension,
/// et le prix TCGplayer, seul prix de celles que Cardmarket n'a pas.
fn add_open_cards(
    entries: &mut Vec<PriceFeedEntry>,
    open: &[&CardSet],
    cards: &[Card],
    singles: &CmProductList,
    sealed: &CmProductList,
    guide: &CmPriceGuide,
    market: &UsMarket,
) -> AddedCards {
    let known = known_expansions();
    let fixed = known_products();
    let index = Expansions::new(&singles.products, &sealed.products);
    let expansion_of: HashMap<i64, i64> =
        singles.products.iter().map(|p| (p.id_product, p.id_expansion)).collect();
    let product_names: HashMap<i64, &str> =
        singles.products.iter().map(|p| (p.id_product, p.name.as_str())).collect();
    let prices: HashMap<i64, &CmPriceEntry> = guide.price_guides.iter().map(|p| (p.id_product, p)).collect();
    let mut by_set: HashMap<&str, Vec<&Card>> = HashMap::new();
    for c in cards {
        by_set.entry(c.set_id.as_str()).or_default().push(c);
    }
    let mut at: HashMap<String, usize> =
        entries.iter().enumerate().map(|(i, e)| (e.catalog_id.clone(), i)).collect();
    // Extensions Cardmarket déjà prises par TCGdex : une extension absente du fichier relu ne peut
    // pas y prétendre.
    let mut uses: HashMap<i64, usize> = HashMap::new();
    for x in entries.iter().filter_map(|e| expansion_of.get(&e.cm_product_id?)) {
        *uses.entry(*x).or_default() += 1;
    }
    let taken: HashSet<i64> = uses
        .into_iter()
        .filter(|(x, n)| n * 5 > index.products(*x).len())
        .map(|(x, _)| x)
        .chain(known.values().copied())
        .collect();

    let mut added = AddedCards::default();
    for set in open {
        let Some(list) = by_set.get(set.id.as_str()) else { continue };
        let products = market.products_of(&set.id);
        let names: HashMap<i64, &str> = products.iter().map(|p| (p.product_id, p.name.as_str())).collect();
        let tcg: HashMap<&str, i64> = list
            .iter()
            .filter_map(|c| {
                let id = catalog_product_id(&c.id, &c.set_id, c.image_url.as_deref()).or_else(|| {
                    product_for_card(&c.number, &c.name_en, products).map(|p| p.product_id)
                })?;
                Some((c.id.as_str(), id))
            })
            .collect();
        let named: Vec<OpenCard> = list
            .iter()
            .map(|c| OpenCard {
                id: c.id.clone(),
                set_id: c.set_id.clone(),
                number: c.number.clone(),
                // Le nom anglais de TCGplayer : celui du catalogue est parfois en japonais.
                name: tcg
                    .get(c.id.as_str())
                    .and_then(|id| names.get(id))
                    .map_or_else(|| c.name_en.clone(), |n| n.to_string()),
            })
            .collect();
        let refs: Vec<&OpenCard> = named.iter().collect();
        // Sans fichier relu, il faut plusieurs noms différents pour reconnaître une extension : dix-sept
        // « Pikachu » iraient aussi bien ailleurs.
        let distinct: HashSet<_> = named.iter().filter_map(|c| comparable_name(&c.name)).collect();
        let expansion = known.get(set.id.as_str()).copied().or_else(|| {
            if distinct.len() < 5 {
                return None;
            }
            let found = index.candidates(&refs, &taken);
            let choice = clear_match(&found, base_cards(&refs).len());
            if let Some(x) = choice {
                eprintln!("ℹ {} ({}) rattachée d'office à l'extension Cardmarket {x} : à relire", set.id, set.name_en);
            }
            choice
        });
        let mut found = expansion.map_or_else(HashMap::new, |x| align(&refs, index.products(x)));
        for (id, p) in &mut found {
            *p = fixed.get(id.as_str()).copied().unwrap_or(*p);
        }
        let mirrors = mirror_cards(&refs);
        // Fiches que TCGdex donne déjà à d'autres cartes de l'extension.
        let mut kept: HashSet<i64> = HashSet::new();
        for c in list {
            let product = at.get(&c.id).and_then(|i| entries[*i].cm_product_id);
            kept.extend(product.filter(|p| expansion_of.get(p).copied() == expansion));
        }

        for card in list {
            let i = *at.entry(card.id.clone()).or_insert_with(|| {
                entries.push(PriceFeedEntry { catalog_id: card.id.clone(), ..Default::default() });
                entries.len() - 1
            });
            let e = &mut entries[i];
            let product_id = tcg.get(card.id.as_str()).copied();
            if e.tp_market_usd.is_none() {
                e.tp_market_usd = product_id
                    .and_then(|id| market.prices.get(&id))
                    .and_then(|p| card_market_cents(p, card.default_finish != CardFinish::Normal));
            }
            e.tcgplayer_id = e.tcgplayer_id.or(product_id);

            let right = |p: i64| expansion.is_none() || expansion_of.get(&p).copied() == expansion;
            if e.cm_product_id.is_some_and(right) {
                continue;
            }
            if e.cm_product_id.is_some() {
                // La fiche d'une autre extension (promo japonaise du même nom) : son prix est faux.
                *e = PriceFeedEntry {
                    catalog_id: e.catalog_id.clone(),
                    tp_market_usd: e.tp_market_usd,
                    tcgplayer_id: e.tcgplayer_id,
                    cm_product_id: Some(0),
                    ..Default::default()
                };
                added.moved += 1;
            }
            if let Some(p) = found.get(&card.id).filter(|p| !kept.contains(p)) {
                e.cm_product_id = Some(*p);
                // Nom anglais, pour que la recherche sur Cardmarket trouve la carte.
                if comparable_name(&card.name_en).is_none() {
                    e.cm_name = product_names.get(p).map(|n| n.to_string());
                }
                // Une fiche sans vente n'a qu'une annonce, parfois à 95 000 € : ce n'est pas une cote.
                if let Some(price) = prices.get(p).filter(|p| was_sold(p)) {
                    set_cardmarket_prices(e, price);
                }
            } else if let Some(p) = mirrors.get(&card.id).and_then(|base| found.get(base)) {
                // Version miroir : les colonnes « reverse » de la fiche de la carte simple.
                e.cm_product_id = Some(*p);
                if let Some(price) = prices.get(p).filter(|p| cents(p.trend).is_some() && cents(p.trend_holo).is_some()) {
                    e.cm_low = cents(price.low_holo);
                    e.cm_trend = cents(price.trend_holo);
                    e.cm_avg1 = cents(price.avg1_holo);
                    e.cm_avg7 = cents(price.avg7_holo);
                    e.cm_avg30 = cents(price.avg30_holo);
                }
            }
            if e.reference_eur_cents().is_some() {
                added.euros += 1;
            } else if e.tp_market_usd.is_some() {
                added.dollars += 1;
            }
        }
    }
    entries.retain(|e| {
        e.reference_eur_cents().is_some() || e.tp_market_usd.is_some() || e.cm_product_id.is_some()
    });
    added
}

// ---------------------------------------------------------------------------------------------
// pokemontcg.io : liens exacts vers Cardmarket
// ---------------------------------------------------------------------------------------------

/// Une extension n'est relevée sur pokemontcg.io qu'une fois par période.
const PTCG_REFRESH_DAYS: i64 = 30;
/// Temps maximal passé chaque jour sur pokemontcg.io.
const PTCG_BUDGET: Duration = Duration::from_secs(25 * 60);

/// Clé du cache des identifiants pokemontcg.io qui garde la date du dernier relevé d'une
/// extension. Le préfixe « @ » ne peut pas être un identifiant de carte du catalogue.
fn ptcg_set_marker(set_id: &str) -> String {
    format!("@set:{set_id}")
}

async fn ptcg_ids(
    client: &reqwest::Client,
    cards: &[Card],
    sets: &[SetRef],
    cache: BTreeMap<String, String>,
) -> BTreeMap<String, String> {
    let theirs: PtcgList<PtcgSet> = match get_json(
        client,
        &format!("{PTCG_API}/sets?pageSize=250&select=id,name,total,printedTotal"),
    )
    .await
    {
        Ok(s) => s,
        Err(e) => {
            eprintln!("⚠ pokemontcg.io {e} : identifiants de la veille conservés");
            return cache;
        }
    };
    let mapping = map_sets_to_ptcg(sets, &theirs.data);
    let eligible = sets
        .iter()
        .filter(|s| !s.id.starts_with("pkmn-jp") && !is_digital_only_set(&s.id))
        .count();
    eprintln!(
        "pokemontcg.io : {} extensions sur {eligible} (hors japonaises et Pocket) reliées",
        mapping.len()
    );
    let mut by_set: HashMap<&str, Vec<&Card>> = HashMap::new();
    for c in cards {
        by_set.entry(c.set_id.as_str()).or_default().push(c);
    }
    let mut out = cache;
    // pokemontcg.io est lent (plusieurs secondes par page) et répond souvent en erreur : chaque
    // extension est relevée au plus une fois tous les PTCG_REFRESH_DAYS jours, les jamais
    // relevées d'abord, dans un budget de temps ; le reste est repris le lendemain.
    let today = Utc::now().date_naive();
    let last_fetch = |out: &BTreeMap<String, String>, set: &str| {
        out.get(&ptcg_set_marker(set))
            .and_then(|d| chrono::NaiveDate::parse_from_str(d, "%Y-%m-%d").ok())
    };
    let mut targets: Vec<(&String, &String)> = mapping
        .iter()
        .filter(|(ours, _)| {
            last_fetch(&out, ours).is_none_or(|d| (today - d).num_days() >= PTCG_REFRESH_DAYS)
        })
        .collect();
    targets.sort_by_key(|(ours, _)| (last_fetch(&out, ours), ours.to_string()));
    let fresh = mapping.len() - targets.len();
    eprintln!(
        "pokemontcg.io : {fresh} extensions déjà relevées depuis moins de {PTCG_REFRESH_DAYS} jours, {} à relever",
        targets.len()
    );
    let started = std::time::Instant::now();
    let pending = targets.len();
    for (done, (our_set, ptcg_set)) in targets.into_iter().enumerate() {
        if started.elapsed() > PTCG_BUDGET {
            eprintln!(
                "pokemontcg.io : budget de temps atteint, {} extensions reprises demain",
                pending - done
            );
            break;
        }
        let mut numbers: HashMap<String, String> = HashMap::new();
        let mut page = 1;
        let mut ok = true;
        loop {
            // API gratuite sans clé : 30 requêtes par minute au plus.
            tokio::time::sleep(Duration::from_millis(2_100)).await;
            let url = format!(
                "{PTCG_API}/cards?q=set.id:{ptcg_set}&select=id,number&pageSize=250&page={page}"
            );
            match get_json::<PtcgList<PtcgCard>>(client, &url).await {
                Ok(list) => {
                    let got = list.data.len();
                    numbers.extend(list.data.into_iter().map(|c| (c.number, c.id)));
                    if got < 250 || numbers.len() as u32 >= list.total_count {
                        break;
                    }
                    page += 1;
                }
                Err(e) => {
                    eprintln!("⚠ pokemontcg.io {e}");
                    ok = false;
                    break;
                }
            }
        }
        if !ok {
            continue;
        }
        out.insert(ptcg_set_marker(our_set), today.format("%Y-%m-%d").to_string());
        for card in by_set.get(our_set.as_str()).into_iter().flatten() {
            match numbers.get(&ptcg_number(&card.number)) {
                Some(id) => {
                    out.insert(card.id.clone(), id.clone());
                }
                None => {
                    out.remove(&card.id);
                }
            }
        }
    }
    out
}

// ---------------------------------------------------------------------------------------------
// Historique et tendances
// ---------------------------------------------------------------------------------------------

fn sealed_family(category: SealedCategory) -> TrendFamily {
    match category {
        SealedCategory::EliteTrainerBox => TrendFamily::Etb,
        SealedCategory::BoosterBox => TrendFamily::Displays,
        _ => TrendFamily::Sealed,
    }
}

fn update_history(
    dir: &Path,
    entries: &[PriceFeedEntry],
    card_sets: &HashMap<String, String>,
    sealed_ids: &HashSet<String>,
    previous: Option<&PriceFeed>,
    today: chrono::NaiveDate,
) -> Result<BTreeMap<String, HistoryFile>, Box<dyn std::error::Error>> {
    std::fs::create_dir_all(dir)?;
    let estimated: HashSet<&str> =
        entries.iter().filter(|e| e.estimated).map(|e| e.catalog_id.as_str()).collect();
    // Cartes passées d'une fiche Cardmarket à une autre : leurs anciens relevés sont ceux d'un
    // autre produit.
    let before: HashMap<&str, i64> = previous
        .iter()
        .flat_map(|f| &f.entries)
        .filter_map(|e| Some((e.catalog_id.as_str(), e.cm_product_id?)))
        .collect();
    let moved: HashSet<&str> = entries
        .iter()
        .filter(|e| {
            let old = before.get(e.catalog_id.as_str());
            e.cm_product_id.is_some_and(|new| old.is_some_and(|old| *old != new))
        })
        .map(|e| e.catalog_id.as_str())
        .collect();
    if !moved.is_empty() {
        eprintln!("✓ {} cartes ont changé de fiche : historique repris à zéro", moved.len());
    }
    let mut by_bucket: BTreeMap<String, Vec<DayValue>> = BTreeMap::new();
    for e in entries {
        let (kind, set) = match card_sets.get(&e.catalog_id) {
            Some(set) => (ItemKind::Card, Some(set.as_str())),
            None if sealed_ids.contains(&e.catalog_id) => (ItemKind::Sealed, None),
            None => continue,
        };
        let trend = e.reference_eur_cents();
        // Le prix TCGplayer n'est gardé que faute de cote Cardmarket (scellés surtout).
        let usd = e.tp_market_usd.filter(|_| trend.is_none());
        if trend.is_none() && e.cm_avg1.is_none() && usd.is_none() {
            continue;
        }
        by_bucket
            .entry(history_bucket(kind, &e.catalog_id, set))
            .or_default()
            .push(DayValue {
                catalog_id: e.catalog_id.clone(),
                trend_cents: trend,
                sales_cents: e.cm_avg1,
                usd_cents: usd,
            });
    }
    // Les seaux déjà présents reçoivent aussi le jour (vide), pour rester alignés.
    for item in std::fs::read_dir(dir)? {
        let name = item?.file_name().to_string_lossy().to_string();
        if let Some(bucket) = name.strip_suffix(".json") {
            by_bucket.entry(bucket.to_string()).or_default();
        }
    }
    let mut files = BTreeMap::new();
    for (bucket, values) in by_bucket {
        let path = dir.join(format!("{bucket}.json"));
        let mut file = match std::fs::read(&path) {
            Ok(bytes) => serde_json::from_slice(&bytes).unwrap_or_else(|e| {
                eprintln!("⚠ {} illisible ({e}) : repart de zéro", path.display());
                HistoryFile::new()
            }),
            Err(_) => HistoryFile::new(),
        };
        for v in values.iter().filter(|v| moved.contains(v.catalog_id.as_str())) {
            file.items.remove(&v.catalog_id);
        }
        file.record_day(today, &values);
        for v in values.iter().filter(|v| estimated.contains(v.catalog_id.as_str())) {
            if let Some(t) = v.trend_cents {
                file.drop_incoherent(&v.catalog_id, t);
            }
        }
        file.thin(today);
        if file.items.is_empty() {
            let _ = std::fs::remove_file(&path);
            continue;
        }
        std::fs::write(&path, serde_json::to_vec(&file)?)?;
        files.insert(bucket, file);
    }
    Ok(files)
}

fn trend_candidates(
    files: &BTreeMap<String, HistoryFile>,
    entries: &HashMap<String, &PriceFeedEntry>,
    card_ids: &HashSet<String>,
    sealed: &HashMap<String, SealedCategory>,
) -> Vec<TrendCandidate> {
    // Deux cartes sur la même fiche Cardmarket : l'une des deux n'a pas sa vraie cote, et la même
    // variation sortirait deux fois.
    let mut uses: HashMap<i64, u32> = HashMap::new();
    for e in entries.values().filter(|e| card_ids.contains(&e.catalog_id)) {
        if let Some(p) = e.cm_product_id.filter(|p| *p > 0) {
            *uses.entry(p).or_default() += 1;
        }
    }
    let mut out = Vec::new();
    for file in files.values() {
        for id in file.items.keys() {
            let family = if card_ids.contains(id) {
                // Marché à part, peu de ventes en Europe : il occuperait toute la liste.
                if id.starts_with("pkmn-jp-") {
                    continue;
                }
                TrendFamily::Cards
            } else if let Some(cat) = sealed.get(id) {
                sealed_family(*cat)
            } else {
                continue;
            };
            let Some(entry) = entries.get(id) else { continue };
            if entry.cm_product_id.and_then(|p| uses.get(&p)).is_some_and(|n| *n > 1) {
                continue;
            }
            let points = file.points(id);
            // La cote Cardmarket, sinon (scellés absents de Cardmarket) le prix TCGplayer
            // converti en euros : un pourcentage ne dépend pas de la devise.
            let history: Vec<(chrono::NaiveDate, i64)> = if entry.reference_eur_cents().is_some() {
                points
                    .iter()
                    .filter_map(|p| p.trend_cents.map(|t| (p.day, t)))
                    .collect()
            } else if entry.tp_market_usd.is_some() && family != TrendFamily::Cards {
                points
                    .iter()
                    .filter_map(|p| p.usd_cents.map(|u| (p.day, (u as f64 / 1.08).round() as i64)))
                    .collect()
            } else {
                // Plus coté aujourd'hui : absent des tendances.
                continue;
            };
            let entry = Some(entry);
            out.push(TrendCandidate {
                catalog_id: id.clone(),
                family,
                history,
                avg1: entry.and_then(|e| e.cm_avg1),
                avg7: entry.and_then(|e| e.cm_avg7),
                avg30: entry.and_then(|e| e.cm_avg30),
                other_market: entry.and_then(|e| e.tp_market_usd).map(usd_to_eur_cents),
                estimated: entry.is_some_and(|e| e.estimated),
            });
        }
    }
    out
}

// ---------------------------------------------------------------------------------------------

#[tokio::main]
async fn main() -> Result<(), Box<dyn std::error::Error>> {
    let cli = Cli::parse();
    // Copie de travail : ouvrir la base met son schéma à jour, donc change le fichier et son
    // empreinte (catalog.lock).
    let copy = std::env::temp_dir().join(format!("pepite-catalog-{}.db", std::process::id()));
    std::fs::copy(&cli.catalog, &copy)?;
    let done = build_feed(cli, &copy).await;
    for suffix in ["", "-wal", "-shm"] {
        let _ = std::fs::remove_file(format!("{}{suffix}", copy.display()));
    }
    done
}

async fn build_feed(cli: Cli, catalog: &Path) -> Result<(), Box<dyn std::error::Error>> {
    let db = PriceDexDb::open_file(catalog)?;
    let cards: Vec<Card> = db
        .list_all_cards(200_000)?
        .into_iter()
        .filter(|c| c.id.starts_with("pkmn-"))
        .collect();
    let sealed = db.list_sealed_products()?;
    let mut counts: HashMap<&str, u32> = HashMap::new();
    for c in &cards {
        *counts.entry(c.set_id.as_str()).or_default() += 1;
    }
    let card_sets_list: Vec<CardSet> = db.list_sets(None)?;
    let sets: Vec<SetRef> = card_sets_list
        .iter()
        .map(|s| SetRef {
            card_count: counts.get(s.id.as_str()).copied().unwrap_or(0),
            id: s.id.clone(),
            name_en: s.name_en.clone(),
            printed_total: s.total_cards,
        })
        .collect();
    eprintln!(
        "Catalogue : {} cartes, {} extensions, {} scellés",
        cards.len(),
        sets.len(),
        sealed.len()
    );

    let client = reqwest::Client::builder()
        .user_agent("Pepite-PriceFeed/0.4 (+https://github.com/opendocforge/pricedex)")
        .timeout(Duration::from_secs(120))
        .build()?;
    let ptcg_cache: BTreeMap<String, String> = cli
        .ptcg_cache
        .as_ref()
        .and_then(|p| std::fs::read(p).ok())
        .and_then(|b| serde_json::from_slice(&b).ok())
        .unwrap_or_default();

    let card_ids: Vec<String> = cards.iter().map(|c| c.id.clone()).collect();
    let tcgdex = async {
        if let Some(path) = &cli.cards_from {
            let feed: Option<PriceFeed> =
                std::fs::read(path).ok().and_then(|b| serde_json::from_slice(&b).ok());
            let known: HashSet<&str> = card_ids.iter().map(String::as_str).collect();
            let entries = feed.map(|f| f.entries).unwrap_or_default();
            return entries.into_iter().filter(|e| known.contains(e.catalog_id.as_str())).collect();
        }
        if cli.skip_tcgdex {
            return Vec::new();
        }
        eprintln!("Cotation de {} cartes via TCGdex…", card_ids.len());
        tcgdex_entries(&client, card_ids.clone(), cli.concurrency).await
    };
    let cm_dir = cli.cardmarket_dir.as_deref();
    let cardmarket = async {
        let guide: CmPriceGuide =
            load_or_fetch(&client, cm_dir, "price_guide_6.json", CARDMARKET_PRICE_GUIDE_URL).await?;
        let nonsingles: CmProductList =
            load_or_fetch(&client, cm_dir, "products_nonsingles_6.json", CARDMARKET_NONSINGLES_URL).await?;
        let sealed = cardmarket_sealed(&sealed, &nonsingles, &guide);
        let singles: Result<CmProductList, String> =
            load_or_fetch(&client, cm_dir, "products_singles_6.json", CARDMARKET_SINGLES_URL).await;
        Ok::<_, String>((guide, sealed, singles, nonsingles))
    };
    let ptcg = async {
        if cli.skip_ptcg {
            return ptcg_cache.clone();
        }
        ptcg_ids(&client, &cards, &sets, ptcg_cache.clone()).await
    };
    let (mut card_entries, cardmarket, ptcg) = tokio::join!(tcgdex, cardmarket, ptcg);
    let open = open_sets(&card_sets_list, &cards, &card_entries);
    let market = if cli.skip_tcgcsv {
        UsMarket::default()
    } else {
        us_market(&client, cli.tcgcsv_dir.as_deref(), &card_sets_list, &cards, &card_entries).await
    };
    eprintln!("✓ TCGplayer : {} produits cotés", market.prices.len());
    let sealed_cm = match cardmarket {
        Ok((guide, sealed, singles, nonsingles)) => {
            match singles {
                Ok(singles) => {
                    let by_id: HashMap<&str, &Card> = cards.iter().map(|c| (c.id.as_str(), c)).collect();
                    let n = fix_card_products(&mut card_entries, &by_id, &singles, &guide);
                    eprintln!("✓ {n} cartes rendues à la bonne fiche Cardmarket");
                    let added =
                        add_open_cards(&mut card_entries, &open, &cards, &singles, &nonsingles, &guide, &market);
                    eprintln!(
                        "✓ cartes sans cote chez TCGdex : {} cotées sur Cardmarket, {} au prix américain, \
                         {} retirées de la fiche d'une autre extension",
                        added.euros, added.dollars, added.moved
                    );
                }
                Err(e) => eprintln!("⚠ Fiches Cardmarket des cartes indisponibles : {e}"),
            }
            sealed
        }
        Err(e) => {
            eprintln!("⚠ Cardmarket indisponible : {e}");
            Vec::new()
        }
    };

    let several = add_versions(&mut card_entries, &cards, &market);
    eprintln!("✓ {several} cartes imprimées en plusieurs versions");

    // Fusion par identifiant du catalogue.
    let mut merged: BTreeMap<String, PriceFeedEntry> = BTreeMap::new();
    let cards_priced = card_entries.len();
    for e in card_entries {
        merged.insert(e.catalog_id.clone(), e);
    }
    let quoted: HashSet<&str> =
        sealed_cm.iter().filter(|e| e.reference_eur_cents().is_some()).map(|e| e.catalog_id.as_str()).collect();
    let sealed_tp = tcgplayer_sealed(&sealed, &quoted, &market);
    let sealed_cm_count = quoted.len();
    for e in sealed_cm {
        merged.insert(e.catalog_id.clone(), e);
    }
    let sealed_tp_count = sealed_tp.len();
    for (id, usd) in sealed_tp {
        let e = merged.entry(id.clone()).or_insert_with(|| PriceFeedEntry {
            catalog_id: id.clone(),
            ..Default::default()
        });
        e.tp_market_usd = Some(usd);
        e.tcgplayer_id = sealed_tcgplayer_id(&id);
    }
    for (id, ptcg_id) in ptcg.iter().filter(|(id, _)| !id.starts_with('@')) {
        let e = merged.entry(id.clone()).or_insert_with(|| PriceFeedEntry {
            catalog_id: id.clone(),
            ..Default::default()
        });
        e.ptcg_id = Some(ptcg_id.clone());
    }
    let mut entries: Vec<PriceFeedEntry> = merged.into_values().collect();
    let placeholders = entries.iter_mut().filter_map(|e| e.drop_placeholders().then_some(())).count();
    eprintln!("✓ {placeholders} produits débarrassés d'un prix fictif (« 9 999,99 »)");
    entries.iter_mut().for_each(PriceFeedEntry::correct_outliers);
    eprintln!(
        "✓ {} tendances aberrantes remplacées par la médiane des autres prix",
        entries.iter().filter(|e| e.estimated).count()
    );
    eprintln!(
        "✓ {cards_priced} cartes cotées, {sealed_cm_count} scellés cotés sur Cardmarket, \
         {sealed_tp_count} sur TCGplayer, {} liens exacts",
        ptcg.keys().filter(|k| !k.starts_with('@')).count()
    );
    if cards_priced == 0 && !cli.skip_tcgdex {
        return Err("aucun prix de carte récupéré (TCGdex indisponible ?)".into());
    }

    let generated_at = Utc::now();
    let today = generated_at.date_naive();
    let card_sets: HashMap<String, String> = cards
        .iter()
        .map(|c| (c.id.clone(), c.set_id.clone()))
        .collect();
    let sealed_cats: HashMap<String, SealedCategory> =
        sealed.iter().map(|s| (s.id.clone(), s.category)).collect();
    let sealed_ids: HashSet<String> = sealed_cats.keys().cloned().collect();
    let priced = entries
        .iter()
        .filter(|e| e.reference_eur_cents().is_some() || e.tp_market_usd.is_some())
        .count();

    if let Some(dir) = &cli.history_dir {
        let previous: Option<PriceFeed> = cli
            .previous_feed
            .as_ref()
            .and_then(|p| std::fs::read(p).ok())
            .and_then(|b| serde_json::from_slice(&b).ok());
        let files =
            update_history(dir, &entries, &card_sets, &sealed_ids, previous.as_ref(), today)?;
        eprintln!("✓ historique : {} fichiers", files.len());
        if let Some(path) = &cli.trends_out {
            let by_id: HashMap<String, &PriceFeedEntry> =
                entries.iter().map(|e| (e.catalog_id.clone(), e)).collect();
            let card_id_set: HashSet<String> = card_sets.keys().cloned().collect();
            let candidates = trend_candidates(&files, &by_id, &card_id_set, &sealed_cats);
            let trends = compute_trends(&candidates, generated_at, 25);
            write_json(path, &trends)?;
            eprintln!("✓ tendances → {}", path.display());
        }
    }
    if let Some(path) = &cli.ptcg_cache {
        write_json(path, &ptcg)?;
    }

    let feed = PriceFeed {
        version: PRICE_FEED_VERSION,
        generated_at,
        source: "tcgdex+cardmarket+tcgplayer".into(),
        entries,
    };
    write_json(&cli.out, &feed)?;
    eprintln!("✓ {priced} produits cotés → {}", cli.out.display());
    Ok(())
}

fn write_json<T: serde::Serialize>(
    path: &Path,
    value: &T,
) -> Result<(), Box<dyn std::error::Error>> {
    if let Some(parent) = path.parent() {
        std::fs::create_dir_all(parent)?;
    }
    std::fs::write(path, serde_json::to_vec(value)?)?;
    Ok(())
}
