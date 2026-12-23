//! Génère chaque jour le flux de prix `prices.json`, l'historique des cotes et les tendances.
//!
//! Sources, toutes publiques et gratuites :
//! - TCGdex : cotes Cardmarket et TCGplayer de chaque carte, identifiants des produits ;
//! - Cardmarket (fichiers publics) : cotes des scellés, et des cartes que TCGdex ne cote pas
//!   (japonaises, anciennes extensions, promos), au prix affiché sur Cardmarket ;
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

use chrono::{DateTime, Utc};
use clap::Parser;
use pricedex_db::accuracy::{AccuracyFile, PriceAccuracy};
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
    align, base_cards, clear_match, comparable_name, known_expansions, known_links, known_products,
    mirror_cards, Expansions, OpenCard,
};
use pricedex_importer::cardmarket_sealed::{
    confirm_sealed_price, match_sealed, quoted_products, sealed_quote, LinkedCard, Markets,
};
use pricedex_importer::cardmarket_versions::{
    is_pattern, pattern_expansion, pattern_quotes, prize_products, prize_series, Original, PatternCard, Reprint,
};
use pricedex_importer::download::load_or_fetch;
use pricedex_importer::market_sources::{
    cents, is_digital_only_set, resolve_card_products, CardRef, CmPriceEntry, CmPriceGuide, CmProduct,
    CmProductList, SealedRef, TcgcsvGroup, TcgcsvList, TcgcsvPrice,
    CARDMARKET_NONSINGLES_URL, CARDMARKET_PRICE_GUIDE_URL, CARDMARKET_SINGLES_URL, TCGCSV_API,
    TCGCSV_CATEGORIES,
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
    /// Comparaisons des derniers jours entre cotes et ventes : relues, complétées et réécrites.
    #[arg(long)]
    accuracy_file: Option<PathBuf>,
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

/// Reprend dans le guide du jour les prix des cartes : TCGdex, qui les relie à leur fiche, recopie ce guide
/// avec parfois un jour de retard. Rend le nombre de cartes dont un prix a changé.
fn refresh_card_prices(entries: &mut [PriceFeedEntry], guide: &CmPriceGuide) -> usize {
    let prices: HashMap<i64, &CmPriceEntry> =
        guide.price_guides.iter().filter(|p| was_sold(p)).map(|p| (p.id_product, p)).collect();
    let mut changed = 0;
    for e in entries {
        let Some(price) = e.cm_product_id.and_then(|p| prices.get(&p)) else { continue };
        let before = e.clone();
        set_cardmarket_prices(e, price);
        changed += usize::from(*e != before);
    }
    changed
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

/// Fichiers publics de Cardmarket ; `singles` est vide quand leur liste n'a pas pu être lue.
struct CardmarketFiles {
    guide: CmPriceGuide,
    singles: Vec<CmProduct>,
    sealed: Vec<CmProduct>,
}

/// Relie les scellés du catalogue aux fiches Cardmarket. Se fait après les cartes : ce sont elles qui
/// disent quelle extension se cache derrière un numéro.
fn cardmarket_sealed(
    files: &CardmarketFiles,
    sealed: &[SealedProduct],
    sets: &[CardSet],
    cards: &[Card],
    entries: &[PriceFeedEntry],
    market: &UsMarket,
) -> Vec<PriceFeedEntry> {
    let guide = &files.guide;
    let refs: Vec<SealedRef> = sealed
        .iter()
        .map(|s| SealedRef { id: s.id.clone(), name_en: s.name_en.clone(), category: s.category.as_str().to_string() })
        .collect();
    let set_of: HashMap<&str, &str> = cards.iter().map(|c| (c.id.as_str(), c.set_id.as_str())).collect();
    let linked = entries.iter().filter_map(|e| {
        Some(LinkedCard {
            set_id: set_of.get(e.catalog_id.as_str())?,
            cardmarket: e.cm_product_id?,
            tcgplayer: e.tcgplayer_id,
        })
    });
    let in_catalog: HashSet<&String> = refs.iter().map(|s| &s.id).collect();
    let found = match_sealed(&Markets {
        sealed: &refs,
        products: &files.sealed,
        singles: &files.singles,
        cards: linked.collect(),
        set_names: sets.iter().map(|s| (s.id.as_str(), s.name_en.as_str())).collect(),
        group_of: market.products.iter().flat_map(|(g, l)| l.iter().map(|p| (p.product_id, *g))).collect(),
        group_names: market.group_names.iter().map(|(g, n)| (*g, n.as_str())).collect(),
        quoted: quoted_products(guide),
    });
    eprintln!(
        "Cardmarket : guide du {} ({} prix) ; scellés : {} reliés, {} douteux, {} fiches cotées sans équivalent",
        guide.created_at.as_deref().unwrap_or("?"),
        guide.price_guides.len(),
        found.links.len(),
        found.unsure,
        found.missing.iter().filter(|p| !in_catalog.contains(&p.catalog_id())).count(),
    );
    let prices: HashMap<i64, &CmPriceEntry> = guide.price_guides.iter().map(|p| (p.id_product, p)).collect();
    let names: HashMap<i64, &str> = files.sealed.iter().map(|p| (p.id_product, p.name.as_str())).collect();
    found
        .links
        .into_iter()
        .map(|(catalog_id, product)| PriceFeedEntry {
            catalog_id,
            cm_product_id: Some(product),
            cm_name: names.get(&product).map(|n| n.to_string()),
            ..prices.get(&product).map(|p| sealed_quote(p)).unwrap_or_default()
        })
        .collect()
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
    /// Groupe TCGplayer → ses produits, et son nom.
    products: HashMap<u64, Vec<TcgProduct>>,
    group_names: HashMap<u64, String>,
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
    out.group_names = groups.into_iter().map(|(_, g, name)| (g, name)).collect();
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
        // Cardmarket a une colonne « reverse » pour toutes les cartes, même celles du Set de Base. Dans les
        // extensions dont la seule reverse est à motif (« Battle Region »), c'est la cote de ce motif.
        if !versions.contains_key(&CardFinish::ReverseHolo) {
            let reverse = e.cm_reverse_trend.take().filter(|_| pattern_expansion(&card.set_id).is_none());
            let mut patterns = versions.keys().filter(|f| is_pattern(**f));
            if let (Some(cents), Some(only), None) = (reverse, patterns.next(), patterns.next()) {
                e.version_quotes.insert(only.as_str().to_string(), cents);
            }
        }
        e.versions = Some(versions.into_iter().map(|(f, cents)| (f.as_str().to_string(), cents)).collect());
        if e.tp_market_usd.is_none() {
            let prices = market.prices.get(&p.product_id);
            e.tp_market_usd = prices.and_then(|l| card_market_cents(l, card.default_finish != CardFinish::Normal));
        }
    }
    several
}

/// Cote propre à chaque reverse à motif, prise dans l'extension où Cardmarket les range. Renvoie le nombre
/// de cartes complétées.
fn add_pattern_quotes(entries: &mut [PriceFeedEntry], cards: &[Card], files: &CardmarketFiles) -> usize {
    let by_id: HashMap<&str, &Card> = cards.iter().map(|c| (c.id.as_str(), c)).collect();
    let names: HashMap<i64, &str> = files.singles.iter().map(|p| (p.id_product, p.name.as_str())).collect();
    let prices: HashMap<i64, &CmPriceEntry> = files.guide.price_guides.iter().map(|p| (p.id_product, p)).collect();
    // Ces cartes n'existent qu'en reverse : une fiche qui se vend aussi « normale » est autre chose.
    let quote = |product: i64| {
        let price = prices.get(&product).filter(|p| cents(p.avg).is_none())?;
        let e = PriceFeedEntry {
            cm_low: cents(price.low_holo),
            cm_trend: cents(price.trend_holo),
            cm_avg1: cents(price.avg1_holo),
            cm_avg7: cents(price.avg7_holo),
            cm_avg30: cents(price.avg30_holo),
            ..Default::default()
        };
        was_sold(price).then(|| e.reference_eur_cents())?
    };
    let mut found: HashMap<String, BTreeMap<CardFinish, i64>> = HashMap::new();
    let mut by_set: BTreeMap<(&str, i64), Vec<PatternCard>> = BTreeMap::new();
    for e in entries.iter() {
        let Some(card) = by_id.get(e.catalog_id.as_str()) else { continue };
        let Some(expansion) = pattern_expansion(&card.set_id) else { continue };
        let (Some(versions), Some(name)) = (&e.versions, e.cm_product_id.and_then(|p| names.get(&p))) else { continue };
        // Au Japon, la reverse ordinaire (« Mirror Foil ») est elle aussi une fiche à part.
        let apart = |f: &CardFinish| {
            is_pattern(*f) || (*f == CardFinish::ReverseHolo && card.set_id.starts_with("pkmn-jp-"))
        };
        let versions = versions
            .iter()
            .filter_map(|(code, cents)| Some((CardFinish::from_str_code(code)?, *cents)))
            .filter(|(f, _)| apart(f))
            .collect();
        by_set.entry((&card.set_id, expansion)).or_default().push(PatternCard {
            id: &e.catalog_id,
            number: &card.number,
            product_name: name,
            versions,
        });
    }
    for ((_, expansion), list) in by_set {
        let products: Vec<&CmProduct> = files.singles.iter().filter(|p| p.id_expansion == expansion).collect();
        let quotes = pattern_quotes(list, &products, quote);
        found.extend(quotes.into_iter().map(|(id, q)| (id.to_string(), q)));
    }
    let mut completed = 0;
    for e in entries.iter_mut() {
        let Some(quotes) = found.remove(&e.catalog_id).filter(|q| !q.is_empty()) else { continue };
        completed += 1;
        for (finish, cents) in quotes {
            if finish == CardFinish::ReverseHolo {
                e.cm_reverse_trend = Some(cents);
            } else {
                e.version_quotes.insert(finish.as_str().to_string(), cents);
            }
        }
    }
    completed
}

/// Extension du catalogue qui réunit les séries « Prize Pack ».
const PRIZE_PACK_SET: &str = "pkmn-prize-pack";

/// Relie les cartes « Prize Pack » à la fiche de leur série. Renvoie leur nombre, et la fiche de la
/// version holo de celles qui en ont une.
fn link_prize_packs(
    entries: &mut Vec<PriceFeedEntry>,
    cards: &[Card],
    sets: &[CardSet],
    files: &CardmarketFiles,
) -> (usize, HashMap<String, i64>) {
    let names: HashMap<i64, &str> = files.singles.iter().map(|p| (p.id_product, p.name.as_str())).collect();
    let product: HashMap<&str, i64> =
        entries.iter().filter_map(|e| Some((e.catalog_id.as_str(), e.cm_product_id?))).collect();
    let released: HashMap<&str, _> = sets.iter().map(|s| (s.id.as_str(), s.release_date)).collect();
    let originals: Vec<Original> = cards
        .iter()
        .filter(|c| !c.id.starts_with("pkmn-jp-") && c.set_id != PRIZE_PACK_SET)
        .filter_map(|c| {
            Some(Original {
                number: &c.number,
                name: &c.name_en,
                product_name: names.get(product.get(c.id.as_str())?)?,
                released: released.get(c.set_id.as_str()).copied().flatten(),
            })
        })
        .collect();
    let reprints: Vec<Reprint> = cards
        .iter()
        .filter(|c| c.set_id == PRIZE_PACK_SET)
        .map(|c| Reprint { id: &c.id, number: &c.number, name: &c.name_en })
        .collect();
    let links = prize_products(&reprints, &originals, &prize_series(&files.sealed, &files.singles));
    let prices: HashMap<i64, &CmPriceEntry> = files.guide.price_guides.iter().map(|p| (p.id_product, p)).collect();
    let at: HashMap<String, usize> = entries.iter().enumerate().map(|(i, e)| (e.catalog_id.clone(), i)).collect();
    let mut holo = HashMap::new();
    for (id, link) in &links {
        let i = at.get(*id).copied().unwrap_or_else(|| {
            entries.push(PriceFeedEntry { catalog_id: id.to_string(), ..Default::default() });
            entries.len() - 1
        });
        entries[i].cm_product_id = Some(link.product);
        if let Some(price) = prices.get(&link.product).filter(|p| was_sold(p)) {
            set_cardmarket_prices(&mut entries[i], price);
            entries[i].cm_reverse_trend = None;
        }
        holo.extend(link.holo.map(|h| (id.to_string(), h)));
    }
    (links.len(), holo)
}

/// Cote de la version « Cosmos Holo » des cartes Prize Pack que TCGplayer vend sur la même fiche.
fn add_holo_quotes(entries: &mut [PriceFeedEntry], holo: &HashMap<String, i64>, files: &CardmarketFiles) {
    let prices: HashMap<i64, &CmPriceEntry> = files.guide.price_guides.iter().map(|p| (p.id_product, p)).collect();
    let code = CardFinish::Holo.as_str();
    for e in entries.iter_mut().filter(|e| e.versions.as_ref().is_some_and(|v| v.contains_key(code))) {
        let price = holo.get(&e.catalog_id).and_then(|p| prices.get(p)).filter(|p| was_sold(p));
        let Some(price) = price else { continue };
        let mut own = PriceFeedEntry::default();
        set_cardmarket_prices(&mut own, price);
        if let Some(cents) = own.reference_eur_cents() {
            e.version_quotes.insert(code.to_string(), cents);
        }
    }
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
        .chain(known.values().flatten().copied())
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
        let expansions: Vec<i64> = known.get(set.id.as_str()).cloned().unwrap_or_else(|| {
            if distinct.len() < 5 {
                return Vec::new();
            }
            let found = index.candidates(&refs, &taken);
            let choice = clear_match(&found, base_cards(&refs).len());
            if let Some(x) = choice {
                eprintln!("ℹ {} ({}) rattachée d'office à l'extension Cardmarket {x} : à relire", set.id, set.name_en);
            }
            choice.into_iter().collect()
        });
        let offered: Vec<&CmProduct> = expansions.iter().flat_map(|x| index.products(*x)).copied().collect();
        let mut found = align(&refs, &offered);
        for (id, p) in &mut found {
            *p = fixed.get(id.as_str()).copied().unwrap_or(*p);
        }
        let mirrors = mirror_cards(&refs);
        // Fiches que TCGdex donne déjà à d'autres cartes de l'extension.
        let mut kept: HashSet<i64> = HashSet::new();
        for c in list {
            let product = at.get(&c.id).and_then(|i| entries[*i].cm_product_id);
            kept.extend(product.filter(|p| expansion_of.get(p).is_some_and(|x| expansions.contains(x))));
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

            let right = |p| expansions.is_empty() || expansion_of.get(&p).is_some_and(|x| expansions.contains(x));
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
// Historique et tendances
// ---------------------------------------------------------------------------------------------

fn sealed_family(category: SealedCategory) -> TrendFamily {
    match category {
        SealedCategory::EliteTrainerBox => TrendFamily::Etb,
        SealedCategory::BoosterBox => TrendFamily::Displays,
        _ => TrendFamily::Sealed,
    }
}

/// Compare le flux de la veille aux ventes du jour. Un fichier illisible repart de zéro : la mesure ne doit
/// jamais empêcher les prix de sortir.
fn measure_accuracy<'a>(
    path: &Path,
    previous: Option<&PriceFeed>,
    cards: impl Iterator<Item = &'a PriceFeedEntry>,
    at: DateTime<Utc>,
) -> Result<Option<PriceAccuracy>, Box<dyn std::error::Error>> {
    let mut file: AccuracyFile =
        std::fs::read(path).ok().and_then(|b| serde_json::from_slice(&b).ok()).unwrap_or_default();
    let compared = previous.map_or(0, |feed| file.record(&feed.entries, feed.generated_at, cards, at));
    let summary = file.summary();
    match &summary {
        Some(s) => eprintln!("✓ {compared} cotes comparées aux ventes ; écart médian depuis le {} : {} %", s.from, s.all.median),
        None => eprintln!("✓ {compared} cotes comparées aux ventes, trop peu pour un écart médian"),
    }
    write_json(path, &file)?;
    Ok(summary)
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
    let card_sets_list: Vec<CardSet> = db.list_sets(None)?;
    eprintln!(
        "Catalogue : {} cartes, {} extensions, {} scellés",
        cards.len(),
        card_sets_list.len(),
        sealed.len()
    );

    let client = reqwest::Client::builder()
        .user_agent("Pepite-PriceFeed/0.4 (+https://github.com/opendocforge/pricedex)")
        .timeout(Duration::from_secs(120))
        .build()?;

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
        let singles: Result<CmProductList, String> =
            load_or_fetch(&client, cm_dir, "products_singles_6.json", CARDMARKET_SINGLES_URL).await;
        Ok::<_, String>((guide, singles, nonsingles))
    };
    let (mut card_entries, cardmarket) = tokio::join!(tcgdex, cardmarket);
    let open = open_sets(&card_sets_list, &cards, &card_entries);
    let market = if cli.skip_tcgcsv {
        UsMarket::default()
    } else {
        us_market(&client, cli.tcgcsv_dir.as_deref(), &card_sets_list, &cards, &card_entries).await
    };
    eprintln!("✓ TCGplayer : {} produits cotés", market.prices.len());
    let cardmarket = match cardmarket {
        Ok((guide, singles, nonsingles)) => {
            // Les cartes d'un flux déjà fait ont leurs corrections : les relire les effacerait.
            if cli.cards_from.is_none() {
                let n = refresh_card_prices(&mut card_entries, &guide);
                eprintln!("✓ {n} cartes remises au prix du jour de Cardmarket");
            }
            match &singles {
                Ok(singles) => {
                    let by_id: HashMap<&str, &Card> = cards.iter().map(|c| (c.id.as_str(), c)).collect();
                    let n = fix_card_products(&mut card_entries, &by_id, singles, &guide);
                    eprintln!("✓ {n} cartes rendues à la bonne fiche Cardmarket");
                    let added =
                        add_open_cards(&mut card_entries, &open, &cards, singles, &nonsingles, &guide, &market);
                    eprintln!(
                        "✓ cartes sans cote chez TCGdex : {} cotées sur Cardmarket, {} au prix américain, \
                         {} retirées de la fiche d'une autre extension",
                        added.euros, added.dollars, added.moved
                    );
                }
                Err(e) => eprintln!("⚠ Fiches Cardmarket des cartes indisponibles : {e}"),
            }
            let singles = singles.map(|l| l.products).unwrap_or_default();
            Some(CardmarketFiles { guide, singles, sealed: nonsingles.products })
        }
        Err(e) => {
            eprintln!("⚠ Cardmarket indisponible : {e}");
            None
        }
    };

    let prize_holo = cardmarket.as_ref().map_or_else(HashMap::new, |files| {
        let (linked, holo) = link_prize_packs(&mut card_entries, &cards, &card_sets_list, files);
        eprintln!("✓ {linked} cartes Prize Pack reliées à leur série");
        holo
    });
    let several = add_versions(&mut card_entries, &cards, &market);
    eprintln!("✓ {several} cartes imprimées en plusieurs versions");
    if let Some(files) = &cardmarket {
        let patterns = add_pattern_quotes(&mut card_entries, &cards, files);
        add_holo_quotes(&mut card_entries, &prize_holo, files);
        let quotes: usize = card_entries.iter().map(|e| e.version_quotes.len()).sum();
        eprintln!("✓ {patterns} cartes à motif cotées à part, {quotes} versions cotées sur Cardmarket");
    }
    let sealed_cm = cardmarket.as_ref().map_or_else(Vec::new, |files| {
        cardmarket_sealed(files, &sealed, &card_sets_list, &cards, &card_entries, &market)
    });
    // Prix de vente moyen de chaque fiche : le flux n'a pas de champ pour lui.
    let averages: HashMap<i64, i64> = cardmarket
        .iter()
        .flat_map(|files| &files.guide.price_guides)
        .filter_map(|p| Some((p.id_product, cents(p.avg)?)))
        .collect();

    // Fusion par identifiant du catalogue.
    let mut merged: BTreeMap<String, PriceFeedEntry> = BTreeMap::new();
    let cards_priced = card_entries.len();
    for e in card_entries {
        merged.insert(e.catalog_id.clone(), e);
    }
    let average = |e: &PriceFeedEntry| averages.get(&e.cm_product_id?).copied();
    let quoted: HashSet<&str> = sealed_cm
        .iter()
        .filter(|e| {
            let mut alone = (*e).clone();
            confirm_sealed_price(&mut alone, average(e));
            alone.cm_trend.is_some()
        })
        .map(|e| e.catalog_id.as_str())
        .collect();
    let sealed_tp = tcgplayer_sealed(&sealed, &quoted, &market);
    let sealed_linked: Vec<String> = sealed_cm.iter().map(|e| e.catalog_id.clone()).collect();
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
    let mut sealed_cm_count = 0;
    for id in &sealed_linked {
        if let Some(e) = merged.get_mut(id) {
            confirm_sealed_price(e, average(e));
            sealed_cm_count += usize::from(e.cm_trend.is_some());
        }
    }
    let links = known_links();
    let mut linked = 0;
    for card in &cards {
        let Some(path) = links.get(card.id.as_str()) else { continue };
        let e = merged.entry(card.id.clone()).or_insert_with(|| PriceFeedEntry {
            catalog_id: card.id.clone(),
            ..Default::default()
        });
        e.cm_path = Some(path.to_string());
        linked += 1;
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
         {sealed_tp_count} sur TCGplayer, {linked} liens exacts"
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

    let previous: Option<PriceFeed> = cli
        .previous_feed
        .as_ref()
        .and_then(|p| std::fs::read(p).ok())
        .and_then(|b| serde_json::from_slice(&b).ok());
    let accuracy = match &cli.accuracy_file {
        Some(path) => {
            let in_catalog = |e: &&PriceFeedEntry| card_sets.contains_key(&e.catalog_id);
            measure_accuracy(path, previous.as_ref(), entries.iter().filter(in_catalog), generated_at)?
        }
        None => None,
    };
    if let Some(dir) = &cli.history_dir {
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

    let feed = PriceFeed {
        version: PRICE_FEED_VERSION,
        generated_at,
        source: "tcgdex+cardmarket+tcgplayer".into(),
        language: None,
        accuracy,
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

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn a_card_takes_the_price_of_the_day_in_the_guide() {
        let linked = |product: i64| PriceFeedEntry {
            catalog_id: format!("c{product}"),
            cm_product_id: Some(product),
            cm_trend: Some(1_000),
            tp_market_usd: Some(1_200),
            ..Default::default()
        };
        let guide: CmPriceGuide = serde_json::from_value(serde_json::json!({ "priceGuides": [
            { "idProduct": 1, "low": 9.5, "trend": 12.34, "avg1": 11.0 },
            { "idProduct": 2, "low": 3.0 },
        ]}))
        .unwrap();
        let mut entries = [linked(1), linked(2), linked(3)];
        assert_eq!(refresh_card_prices(&mut entries, &guide), 1);
        assert_eq!((entries[0].cm_trend, entries[0].cm_avg1, entries[0].tp_market_usd), (Some(1_234), Some(1_100), Some(1_200)));
        // Sans vente dans le guide, ou absente du guide : la cote connue reste.
        assert_eq!(entries[1..], [linked(2), linked(3)]);
    }
}
