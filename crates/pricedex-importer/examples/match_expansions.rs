//! Propose l'extension Cardmarket de chaque extension que TCGdex ne cote pas, pour relire et
//! compléter `data/cardmarket_expansions.tsv` à la main.
//!
//! Tout est lu sur le disque (aucun appel réseau) :
//!
//! ```text
//! cargo run --release -p pricedex-importer --example match_expansions -- \
//!     <catalogue.db> <prices.json> <dossier Cardmarket> <dossier tcgcsv> > propositions.tsv
//! ```
//!
//! Dossier Cardmarket : `products_singles_6.json`, `products_nonsingles_6.json`,
//! `price_guide_6.json`. Dossier tcgcsv : `groups-3.json`, `groups-85.json`, `products-<groupe>.json`,
//! `prices-<groupe>.json`.

use std::collections::{HashMap, HashSet};
use std::path::Path;

use pricedex_db::feed::PriceFeed;
use pricedex_db::PriceDexDb;
use pricedex_importer::card_match::{align, base_cards, clear_match, Expansions, OpenCard};
use pricedex_importer::market_sources::*;
use pricedex_importer::tcgplayer_cards::*;
use serde::de::DeserializeOwned;

fn read<T: DeserializeOwned>(path: &Path) -> Option<T> {
    serde_json::from_slice(&std::fs::read(path).ok()?).ok()
}

fn main() {
    let args: Vec<String> = std::env::args().skip(1).collect();
    let [catalog, feed, cm, csv] = args.as_slice() else {
        panic!("usage : match_expansions <catalogue> <flux> <dossier Cardmarket> <dossier tcgcsv>");
    };
    let (cm, csv) = (Path::new(cm), Path::new(csv));
    let db = PriceDexDb::open_file(Path::new(catalog)).expect("catalogue");
    let feed: PriceFeed = read(Path::new(feed)).expect("flux");
    let singles: CmProductList = read(&cm.join("products_singles_6.json")).expect("singles");
    let sealed: CmProductList = read(&cm.join("products_nonsingles_6.json")).expect("scellés");
    let guide: CmPriceGuide = read(&cm.join("price_guide_6.json")).expect("guide");

    let expansion_of: HashMap<i64, i64> =
        singles.products.iter().map(|p| (p.id_product, p.id_expansion)).collect();
    let expansions = Expansions::new(&singles.products, &sealed.products);
    let priced: HashSet<&str> = feed
        .entries
        .iter()
        .filter(|e| e.reference_eur_cents().is_some())
        .map(|e| e.catalog_id.as_str())
        .collect();
    // Extensions déjà rattachées par TCGdex, hors cartes isolées.
    let mut uses: HashMap<i64, usize> = HashMap::new();
    for x in feed.entries.iter().filter_map(|e| expansion_of.get(&e.cm_product_id?)) {
        *uses.entry(*x).or_default() += 1;
    }
    let used: HashSet<i64> =
        uses.into_iter().filter(|(x, n)| n * 5 > expansions.products(*x).len()).map(|(x, _)| x).collect();
    let euros: HashMap<i64, f64> = guide
        .price_guides
        .iter()
        .filter_map(|p| Some((p.id_product, p.trend.or(p.avg30).filter(|v| *v > 0.0)?)))
        .collect();

    let mut sets: Vec<_> = db.list_sets(None).expect("extensions");
    sets.retain(|s| s.id.starts_with("pkmn-") && !is_digital_only_set(&s.id));
    let mut cards: HashMap<String, Vec<pricedex_domain::Card>> = HashMap::new();
    for c in db.list_all_cards(200_000).expect("cartes") {
        cards.entry(c.set_id.clone()).or_default().push(c);
    }

    let mut groups: Vec<(u32, u64, String)> = Vec::new();
    for category in [POKEMON, POKEMON_JAPAN] {
        let list: TcgcsvList<TcgcsvGroup> =
            read(&csv.join(format!("groups-{category}.json"))).expect("groupes");
        groups.extend(list.results.into_iter().map(|g| (category, g.group_id, g.name)));
    }
    let mut products: HashMap<u64, Vec<TcgProduct>> = HashMap::new();
    let mut names: HashMap<i64, String> = HashMap::new();
    let mut dollars: PricesByProduct = HashMap::new();
    for (_, g, _) in &groups {
        if let Some(l) = read::<TcgcsvList<TcgProduct>>(&csv.join(format!("products-{g}.json"))) {
            names.extend(l.results.iter().map(|p| (p.product_id, p.name.clone())));
            products.insert(*g, l.results);
        }
        if let Some(l) = read::<TcgcsvList<TcgcsvPrice>>(&csv.join(format!("prices-{g}.json"))) {
            for p in l.results {
                dollars.entry(p.product_id).or_default().push(p);
            }
        }
    }

    println!("# extension\tnom\tcartes\tdéjà cotées\tavec prix US\tchoix sûr\tcandidats");
    let (mut total, mut euro, mut dollar) = (0usize, 0usize, 0usize);
    for set in &sets {
        let Some(list) = cards.get(&set.id) else { continue };
        let done = list.iter().filter(|c| priced.contains(c.id.as_str())).count();
        if done * 5 > list.len() {
            continue;
        }
        let category = if set.id.starts_with("pkmn-jp-") { POKEMON_JAPAN } else { POKEMON };
        let group = group_for_set(
            &set.id,
            &set.name_en,
            groups.iter().filter(|(c, _, _)| *c == category).map(|(_, g, n)| (*g, n.as_str())),
        );
        let open: Vec<(OpenCard, Option<i64>)> = list
            .iter()
            .map(|c| {
                let id = catalog_product_id(&c.id, &c.set_id, c.image_url.as_deref()).or_else(|| {
                    product_for_card(&c.number, &c.name_en, products.get(&group?)?).map(|p| p.product_id)
                });
                let name = id.and_then(|id| names.get(&id)).unwrap_or(&c.name_en).clone();
                let card = OpenCard { id: c.id.clone(), set_id: c.set_id.clone(), number: c.number.clone(), name };
                (card, id)
            })
            .collect();
        let us = |id: &str| -> Option<f64> {
            let (_, product) = open.iter().find(|(c, _)| c.id == id)?;
            card_market_cents(dollars.get(&(*product)?)?, true).map(|c| c as f64 / 108.0)
        };
        let all = open.len();
        let refs: Vec<&OpenCard> = open.iter().map(|(c, _)| c).collect();
        let found = expansions.candidates(&refs, &used);
        let choice = clear_match(&found, base_cards(&refs).len());
        let with_us = refs.iter().filter(|c| us(&c.id).is_some()).count();
        total += all;
        let covered = choice.map_or(HashSet::new(), |x| {
            align(&refs, expansions.products(x))
                .into_iter()
                .filter(|(_, p)| euros.contains_key(p))
                .map(|(id, _)| id)
                .collect()
        });
        euro += covered.len();
        dollar += open.iter().filter(|(c, _)| !covered.contains(&c.id) && us(&c.id).is_some()).count();
        let detail: Vec<String> = found
            .iter()
            .take(4)
            .map(|f| {
                let pairs = align(&refs, expansions.products(f.expansion));
                // Écart médian (en facteur) entre l'euro et le dollar : proche de 1 pour la bonne
                // extension, très différent pour une impression chinoise.
                let mut gaps: Vec<f64> =
                    pairs.iter().filter_map(|(id, p)| Some(euros.get(p)? / us(id)?)).collect();
                gaps.sort_by(f64::total_cmp);
                let gap = gaps.get(gaps.len() / 2).map_or("-".into(), |g| format!("{g:.2}"));
                format!(
                    "{} {:.2} {}/{} ×{gap}{} « {} »",
                    f.expansion,
                    f.score,
                    f.matched,
                    f.size,
                    if f.other_asian { " AUTRE LANGUE" } else { "" },
                    f.sealed.first().map_or("aucun scellé", String::as_str)
                )
            })
            .collect();
        println!(
            "{}\t{}\t{}\t{done}\t{with_us}\t{}\t{}",
            set.id,
            set.name_en,
            refs.len(),
            choice.map_or("-".into(), |c| c.to_string()),
            detail.join(" | ")
        );
    }
    eprintln!("{total} cartes sans cote : {euro} trouvées sur Cardmarket (choix sûrs), {dollar} de plus au prix américain");
}
