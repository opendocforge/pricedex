//! Cartes en chinois simplifié, d'après la liste publique de Cardmarket : nom anglais, attaques et cote en euros.
//!
//! La liste ne donne ni numéro ni image. Le nom, les attaques et le rang de la version sont donc tout ce qui
//! distingue deux cartes, et chaque fiche mène à la page Cardmarket de sa carte. Tout est pur ici.

use std::collections::{BTreeMap, HashMap};

use pricedex_db::catalog_update::{CardUpdate, SealedUpdate, SetUpdate};
use pricedex_db::language_packs::{LanguagePack, LANGUAGE_PACK_VERSION};
use pricedex_db::feed::PriceFeedEntry;
use pricedex_domain::{language_prefix, CardLanguage};

use crate::cardmarket_sealed::{category_of_product, confirm_sealed_price, sealed_quote};
use crate::catalog_builder::{content_revision, most_voted, Translator};
use crate::market_sources::{cents, CmPriceEntry, CmProduct};

/// Extensions dont les scellés ne disent pas clairement le nom : numéro Cardmarket, code, nom français, nom anglais.
const SET_NAMES: &str = include_str!("../data/chinese_sets.tsv");

pub struct ChineseCards {
    pub pack: LanguagePack,
    /// Cotes des cartes et des scellés de `pack`.
    pub quotes: Vec<PriceFeedEntry>,
    /// Extensions nommées d'après un de leurs scellés : numéro Cardmarket, nom, cartes.
    pub unnamed_sets: Vec<(i64, String, usize)>,
}

/// « CSV3C: Fearless Terastal Booster » → (« CSV3C », « Fearless Terastal Booster »).
fn code_and_name(sealed_name: &str) -> Option<(&str, &str)> {
    let (code, name) = sealed_name.split_once(": ")?;
    let plain = code.chars().all(|c| c.is_ascii_alphanumeric() || c == '.');
    let ours = ["CS", "CBB", "151C"].iter().any(|start| code.starts_with(start));
    (plain && ours && code.ends_with('C')).then_some((code, name.trim()))
}

fn is_simplified(sealed_name: &str) -> bool {
    code_and_name(sealed_name).is_some() || ["Simplified Chinese", "S-Ch"].iter().any(|w| sealed_name.contains(w))
}

/// « Fearless Terastal Jumbo Booster Box » → « Fearless Terastal » ; rien pour un coffret.
fn name_of_boosters(sealed_name: &str) -> Option<String> {
    let name = ["Booster Box", "Booster"].iter().find_map(|end| sealed_name.strip_suffix(end))?.trim_end();
    let name = name.strip_suffix("Jumbo").unwrap_or(name).replace("S-Ch", "").replace(" - ", ": ");
    let name = name.split_whitespace().collect::<Vec<_>>().join(" ").replace("Vol.1", "Vol. 1");
    (!name.is_empty()).then_some(name)
}

fn count<T: std::hash::Hash + Eq>(all: impl Iterator<Item = T>) -> HashMap<T, usize> {
    all.fold(HashMap::new(), |mut votes, x| {
        *votes.entry(x).or_default() += 1;
        votes
    })
}

struct SetName {
    code: String,
    french: String,
    english: String,
    known: bool,
}

fn set_name(expansion: i64, sealed: &[&CmProduct]) -> SetName {
    let known = SET_NAMES.lines().find_map(|line| {
        let cells: Vec<&str> = line.split('\t').collect();
        let [id, code, french, english] = cells[..] else { return None };
        let name = SetName { code: code.into(), french: french.into(), english: english.into(), known: true };
        (id.parse() == Ok(expansion)).then_some(name)
    });
    known.unwrap_or_else(|| {
        let coded = || sealed.iter().filter_map(|p| code_and_name(&p.name));
        let code = most_voted(count(coded().map(|(code, _)| code))).unwrap_or("CN").to_string();
        let boosters = most_voted(count(coded().filter_map(|(_, name)| name_of_boosters(name))));
        let known = boosters.is_some();
        let first = || coded().map(|(_, name)| name).chain(sealed.iter().map(|p| p.name.as_str())).next();
        let english = boosters.or_else(|| first().map(str::to_string)).unwrap_or_default();
        SetName { code, french: english.clone(), english, known }
    })
}

/// « Chine · Écarlate & Violet (CSV) ».
fn series(code: &str) -> &'static str {
    match code {
        c if c.starts_with("CSM") => "Chine · Soleil & Lune (CSM)",
        c if c.starts_with("CSV") || c.starts_with("CBB") || c.starts_with("151") => "Chine · Écarlate & Violet (CSV)",
        c if c.starts_with("CS") => "Chine · Épée & Bouclier (CS)",
        _ => "Chine · Anniversaires & Promos",
    }
}

/// « Eevee [Vee-Search | Stampede] » → (« Eevee », « Vee-Search | Stampede »). « Heat [R] Energy » reste entier.
fn name_and_attacks(product: &str) -> (String, Option<&str>) {
    let product = product.trim();
    let sexes = [("Nidoran [F]", "Nidoran♀"), ("Nidoran [M]", "Nidoran♂"), (" &female;", "♀"), (" &male;", "♂")];
    let sex = sexes.iter().find(|(written, _)| product.contains(written));
    let (name, attacks) = match product.strip_suffix(']').and_then(|p| p.rsplit_once(" [")) {
        // « Nidoran [F] » n'a pas d'attaque connue.
        Some((name, attacks)) if attacks.len() > 1 || !name.contains("Nidoran") => (name, Some(attacks.trim())),
        _ => (product, None),
    };
    (sex.map_or_else(|| name.to_string(), |(written, sign)| name.replace(written, sign)), attacks)
}

/// Nom français et nom anglais, écrits comme dans notre catalogue.
fn names(product_name: &str, translator: &Translator) -> (String, String) {
    const TYPES: [(&str, &str); 9] = [
        ("[G]", "Grass"),
        ("[R]", "Fire"),
        ("[W]", "Water"),
        ("[L]", "Lightning"),
        ("[P]", "Psychic"),
        ("[F]", "Fighting"),
        ("[D]", "Darkness"),
        ("[M]", "Metal"),
        ("[C]", "Colorless"),
    ];
    // « Boss's Orders - Cyrus », « Professor's Research - Professor Oak ».
    if let Some((card, who)) = product_name.split_once(" - ") {
        return (format!("{} ({who})", translator.french(card)), format!("{card} ({who})"));
    }
    let known = translator.french(product_name);
    let (card, prism) = match product_name.strip_suffix(" ◇") {
        Some(card) if known == product_name => (card, " ◇"),
        _ => (product_name, ""),
    };
    let energy = TYPES.iter().find(|(sign, _)| card.ends_with("Energy") && card.contains(sign));
    let english = energy.map_or_else(|| card.to_string(), |(sign, name)| card.replace(sign, name));
    (format!("{}{prism}", translator.french(&english)), format!("{english}{prism}"))
}

/// Cote d'une carte. Une carte qui n'existe qu'en brillante a ses prix dans les colonnes « holo » du guide.
fn card_quote(price: &CmPriceEntry) -> PriceFeedEntry {
    let positive = |v: Option<f64>| cents(v).filter(|v| *v > 0);
    let (plain, foil) = (positive(price.trend), positive(price.trend_holo));
    let mut quote = sealed_quote(price);
    if plain.is_none() && foil.is_some() {
        quote.cm_low = positive(price.low_holo).or(quote.cm_low);
        quote.cm_trend = foil;
        (quote.cm_avg1, quote.cm_avg7, quote.cm_avg30) =
            (positive(price.avg1_holo), positive(price.avg7_holo), positive(price.avg30_holo));
    } else {
        quote.cm_trend = plain;
        quote.cm_reverse_trend = foil;
    }
    quote.correct_outliers();
    quote
}

pub fn build_pack(
    singles: &[CmProduct],
    sealed: &[CmProduct],
    guide: &[CmPriceEntry],
    translator: &Translator,
) -> ChineseCards {
    let prefix = language_prefix(CardLanguage::Zh).unwrap_or_default();
    let prices: HashMap<i64, &CmPriceEntry> = guide.iter().map(|p| (p.id_product, p)).collect();
    let mut boxes: BTreeMap<i64, Vec<&CmProduct>> = BTreeMap::new();
    for product in sealed {
        boxes.entry(product.id_expansion).or_default().push(product);
    }
    boxes.retain(|_, all| all.iter().any(|p| is_simplified(&p.name)));
    let mut cards: BTreeMap<i64, Vec<&CmProduct>> = BTreeMap::new();
    // Un nom qui commence par un chiffre est une saisie manquée (« 1º23 »).
    let is_card = |p: &&CmProduct| !p.name.contains("Code Card") && !p.name.starts_with(|c: char| c.is_ascii_digit());
    for product in singles.iter().filter(|p| boxes.contains_key(&p.id_expansion)).filter(is_card) {
        cards.entry(product.id_expansion).or_default().push(product);
    }

    let mut result = ChineseCards { pack: LanguagePack::default(), quotes: Vec::new(), unnamed_sets: Vec::new() };
    for (expansion, mut products) in cards {
        let set = set_name(expansion, &boxes[&expansion]);
        let set_id = format!("{prefix}{expansion}");
        if !set.known {
            result.unnamed_sets.push((expansion, set.english.clone(), products.len()));
        }
        result.pack.sets.push(SetUpdate {
            id: set_id.clone(),
            code: set.code.clone(),
            name_fr: set.french,
            name_en: set.english,
            series: series(&set.code).to_string(),
            total_cards: products.len() as u32,
            // Création des fiches sur Cardmarket : elle range les extensions, ce n'est pas leur date de sortie.
            release_date: products.iter().filter_map(|p| p.date_added.as_deref()?.get(..10)).min().map(str::to_string),
        });
        products.sort_by_key(|p| p.id_product);
        let mut faces: HashMap<String, Vec<Option<&str>>> = HashMap::new();
        for product in &products {
            let (name, attacks) = name_and_attacks(&product.name);
            let known = faces.entry(name).or_default();
            if !known.contains(&attacks) {
                known.push(attacks);
            }
        }
        let copies = count(products.iter().map(|p| p.name.as_str()));
        let mut seen: HashMap<&str, usize> = HashMap::new();
        for product in &products {
            let (name, attacks) = name_and_attacks(&product.name);
            let rank = seen.entry(&product.name).or_default();
            *rank += 1;
            // Les attaques ne servent qu'à distinguer deux cartes du même nom.
            let attacks = attacks.filter(|_| faces[&name].len() > 1).map(|a| format!(" [{a}]")).unwrap_or_default();
            let version = if copies[product.name.as_str()] > 1 { format!(" (version {rank})") } else { String::new() };
            let id = format!("{set_id}-{}", product.id_product);
            let (name_fr, name_en) = names(&name, translator);
            result.pack.cards.push(CardUpdate {
                id: id.clone(),
                set_id: Some(set_id.clone()),
                number: Some(String::new()),
                name_fr: Some(format!("{name_fr}{attacks}{version}")),
                name_en: Some(format!("{name_en}{attacks}{version}")),
                pokedex_number: translator.species(name.trim_end_matches(" ◇")),
                ..Default::default()
            });
            let quote = prices.get(&product.id_product).map(|p| card_quote(p)).unwrap_or_default();
            result.quotes.push(PriceFeedEntry {
                catalog_id: id,
                cm_product_id: Some(product.id_product),
                cm_name: Some(product.name.clone()),
                ..quote
            });
        }
        for product in &boxes[&expansion] {
            let Some(category) = category_of_product(product) else { continue };
            let id = format!("{prefix}sealed-cm{}", product.id_product);
            result.pack.sealed.push(SealedUpdate {
                id: id.clone(),
                set_id: Some(set_id.clone()),
                name_fr: product.name.clone(),
                name_en: product.name.clone(),
                category: category.as_str().to_string(),
                ean_barcode: None,
                language: CardLanguage::Zh.as_str().to_string(),
            });
            let mut quote = PriceFeedEntry::default();
            if let Some(price) = prices.get(&product.id_product) {
                quote = sealed_quote(price);
                confirm_sealed_price(&mut quote, cents(price.avg));
            }
            result.quotes.push(PriceFeedEntry {
                catalog_id: id,
                cm_product_id: Some(product.id_product),
                cm_name: Some(product.name.clone()),
                ..quote
            });
        }
    }
    result.pack.version = LANGUAGE_PACK_VERSION;
    result.pack.language = CardLanguage::Zh.as_str().to_string();
    result.pack.revision = content_revision(&result.pack);
    result
}

#[cfg(test)]
mod tests {
    use super::*;
    use pricedex_domain::{Card, CardFinish, TcgGame};

    fn product(id: i64, expansion: i64, category: &str, name: &str) -> CmProduct {
        CmProduct {
            id_product: id,
            name: name.into(),
            category_name: category.into(),
            id_expansion: expansion,
            date_added: Some("2025-05-15 10:00:00".into()),
            ..Default::default()
        }
    }

    fn price(id: i64, trend: Option<f64>, foil: Option<f64>) -> CmPriceEntry {
        let json = serde_json::json!({ "idProduct": id, "trend": trend, "avg7": trend, "trend-holo": foil, "avg7-holo": foil });
        serde_json::from_value(json).unwrap()
    }

    fn western(id: &str, name_en: &str, name_fr: &str, species: Option<u32>) -> Card {
        Card {
            id: id.into(),
            game: TcgGame::Pokemon,
            set_id: "pkmn-sv1".into(),
            number: "001/198".into(),
            name_fr: name_fr.into(),
            name_en: name_en.into(),
            name_jp: None,
            rarity: "Common".into(),
            illustrator: None,
            pokedex_number: species,
            default_finish: CardFinish::Normal,
            image_url: None,
            visual_hash: None,
        }
    }

    fn sample() -> ChineseCards {
        let cards = [
            western("pkmn-sv1-1", "Eevee", "Évoli", Some(133)),
            western("pkmn-sv1-2", "Boss's Orders", "Ordres du Boss", None),
        ];
        let singles = [
            product(1, 10, "Pokémon Single", "Eevee [Tackle]"),
            product(2, 10, "Pokémon Single", "Eevee [Tackle]"),
            product(3, 10, "Pokémon Single", "Eevee [Run Away]"),
            product(4, 10, "Pokémon Single", "Boss's Orders - Cyrus"),
            product(5, 10, "Pokémon Single", "1º23"),
            product(6, 20, "Pokémon Single", "Eevee [Tackle]"),
        ];
        let sealed = [
            product(50, 10, "Pokémon Display", "CSV3C: Fearless Terastal Jumbo Booster Box"),
            product(51, 10, "Pokémon Booster", "CSV3C: Fearless Terastal Booster"),
            product(52, 10, "Pokémon Coin", "CSV3C: Coin"),
            product(60, 20, "Pokémon Display", "Terastal Festival Booster Box"),
        ];
        let guide = [price(1, Some(1.5), Some(4.0)), price(2, Some(0.0), Some(12.0)), price(50, Some(80.0), None)];
        build_pack(&singles, &sealed, &guide, &Translator::new(&cards))
    }

    #[test]
    fn only_simplified_chinese_expansions_make_the_pack() {
        let pack = sample().pack;
        assert_eq!(pack.sets.len(), 1);
        let set = &pack.sets[0];
        assert_eq!((set.id.as_str(), set.code.as_str(), set.name_fr.as_str()), ("pkmn-cn-10", "CSV3C", "Fearless Terastal"));
        assert_eq!(set.series, "Chine · Écarlate & Violet (CSV)");
        assert_eq!((set.total_cards, pack.cards.len(), pack.sealed.len()), (4, 4, 2));
        assert!(pack.cards.iter().all(|c| c.id.starts_with("pkmn-cn-10-")));
        assert_eq!(pack.sealed[0].id, "pkmn-cn-sealed-cm50");
    }

    /// Sans numéro ni image, le nom doit suffire à distinguer deux cartes.
    #[test]
    fn names_tell_two_cards_apart() {
        let pack = sample().pack;
        let names: Vec<&str> = pack.cards.iter().filter_map(|c| c.name_fr.as_deref()).collect();
        assert_eq!(
            names,
            ["Évoli [Tackle] (version 1)", "Évoli [Tackle] (version 2)", "Évoli [Run Away]", "Ordres du Boss (Cyrus)"]
        );
        assert_eq!(pack.cards[0].pokedex_number, Some(133));
        assert_eq!(pack.cards[3].pokedex_number, None);
    }

    #[test]
    fn a_foil_only_card_takes_its_price_from_the_foil_columns() {
        let quotes = sample().quotes;
        let quote = |id: &str| quotes.iter().find(|q| q.catalog_id == id).unwrap();
        assert_eq!((quote("pkmn-cn-10-1").cm_trend, quote("pkmn-cn-10-1").cm_reverse_trend), (Some(150), Some(400)));
        assert_eq!((quote("pkmn-cn-10-2").cm_trend, quote("pkmn-cn-10-2").cm_reverse_trend), (Some(1200), None));
        // Sans cote, la fiche garde son lien Cardmarket.
        assert_eq!((quote("pkmn-cn-10-3").cm_trend, quote("pkmn-cn-10-3").cm_product_id), (None, Some(3)));
        assert_eq!(quote("pkmn-cn-sealed-cm50").cm_trend, Some(8000));
    }

    #[test]
    fn cardmarket_names_are_written_like_ours() {
        let read = |name| name_and_attacks(name);
        assert_eq!(read("Eevee [Vee-Search | Stampede]"), ("Eevee".into(), Some("Vee-Search | Stampede")));
        assert_eq!(read("Heat [R] Energy"), ("Heat [R] Energy".into(), None));
        assert_eq!(read("Nidoran [F] [Poison Horn]"), ("Nidoran♀".into(), Some("Poison Horn")));
        assert_eq!(read("Nidoran &male;"), ("Nidoran♂".into(), None));
        let translator = Translator::new(&[western("a", "Heat Fire Energy", "Énergie Fire Chaleur", None)]);
        assert_eq!(names("Heat [R] Energy", &translator), ("Énergie Fire Chaleur".into(), "Heat Fire Energy".into()));
        assert_eq!(names("Victini ◇", &translator).1, "Victini ◇");
        assert_eq!(name_of_boosters("Black Bolt S-Ch Jumbo Booster Box").as_deref(), Some("Black Bolt"));
        assert_eq!(name_of_boosters("Travel Special Pack"), None);
    }

    #[test]
    fn every_line_of_the_table_is_complete() {
        for line in SET_NAMES.lines() {
            let cells: Vec<&str> = line.split('\t').collect();
            assert!(cells.len() == 4 && cells.iter().all(|c| !c.is_empty()) && cells[0].parse::<i64>().is_ok(), "{line}");
        }
    }
}
